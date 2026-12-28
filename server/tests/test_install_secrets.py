"""The Proxmox installer never puts a password where others can read it: every user on a machine sees the arguments of
every running program, and cloud-init keeps a copy of what it's given."""

import os
import shutil
import subprocess
from pathlib import Path

import pytest
import yaml

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = (ROOT / "ct" / "wiretrack.sh").read_text()
ROOT_PW, ADMIN_PW, NAS_PW = "r00t pw'$x", "adm1n-Pass\"word", "n4s;p%ss word"

STUBS = {
    "pct": """case "$1 $3 $4" in
  "exec -- /usr/sbin/chpasswd") cat >"$OUT/chpasswd" ;;
  "status "*) echo "status: running" ;;
  "exec -- ip") echo "inet 10.0.0.9/24" ;;
  "exec -- hostname") echo 10.0.0.9 ;;
esac
[ "$1" != push ] || { cp "$3" "$OUT/settings"; stat -c %a "$3" >"$OUT/settings.mode"; }""",
    "qm": """case "$1 $2 $3" in
  "guest exec "*) case "$*" in *pass-stdin*) cat >"$OUT/settings"; echo '{"exitcode":0,"exited":1}' ;;
                               *) echo '{"exitcode":0,"out-data":"0"}' ;; esac ;;
  "guest cmd "*) echo '[{"name":"eth0","ip-addresses":[{"ip-address-type":"ipv4","ip-address":"10.0.0.9"}]}]' ;;
esac
case "$*" in *cicustom*vendor=*) cp "$OUT"/snippets/*.yaml "$OUT/cloud-init" ;; esac""",
    "pvesm": """case "$1" in status) printf 'Name\\nlocal\\n' ;; path) echo "$OUT/snippets/x" ;; esac""",
    "smbclient": """cp "$2" "$OUT/smb-login"; stat -c %a "$2" >"$OUT/smb-login.mode"
if grep -q wrong "$2"; then echo "session setup failed: NT_STATUS_LOGON_FAILURE"; exit 1; fi
printf 'Disk|Media|Family photos\\nDisk|C$|Default share\\nIPC|IPC$|IPC\\n'""",
    "curl": """case "$*" in
  *SHA512SUMS*) echo "$IMAGE_SUM  debian-13-genericcloud-amd64.qcow2" ;;
  *" -o "*) while [ "$1" != -o ]; do shift; done; echo image >"$2" ;;
  *) echo "echo installer" ;;
esac""",
    "whiptail": "true", "sleep": "true",
}
IMAGE_SUM = subprocess.run(["sha512sum"], input=b"image\n", capture_output=True).stdout.split()[0].decode()


@pytest.fixture
def host(tmp_path):
    """Runs functions of the installer with stand-ins for Proxmox's tools that note their arguments."""
    bin_dir, out = tmp_path / "bin", tmp_path / "out"
    bin_dir.mkdir()
    (out / "snippets").mkdir(parents=True)
    note = '#!/bin/bash\nprintf "%s\\n" "${0##*/} $*" >>"$OUT/arguments"\n'
    for name, body in STUBS.items():
        (bin_dir / name).write_text(note + body + "\n")
    for name in ("python3", "sed", "awk", "timeout", "openssl", "cat", "grep", "mktemp", "sha512sum"):
        (bin_dir / name).write_text(f'{note}exec {shutil.which(name)} "$@"\n')
    for f in bin_dir.iterdir():
        f.chmod(0o755)
    script = tmp_path / "ct.sh"
    body = SCRIPT.replace("/var/tmp/", f"{tmp_path}/").replace("/tmp/wiretrack-X", f"{tmp_path}/wiretrack-X")
    assert body.rstrip().endswith('main "$@"')
    script.write_text(body.rstrip().removesuffix('main "$@"') + '\neval "$1"\n')

    def run(code, **env):
        r = subprocess.run(["bash", str(script), code], capture_output=True, text=True, timeout=60, env={
            "PATH": f"{bin_dir}:{os.environ['PATH']}", "OUT": str(out), "TMPDIR": str(tmp_path), "HOME": str(tmp_path),
            "IMAGE_SUM": IMAGE_SUM, "CTID": "120", "PW": ROOT_PW, "ADMIN_PASSWORD": ADMIN_PW, "SMB_USER": "nas",
            "SMB_PASS": NAS_PW, "MEDIA": "smb", "MEDIA_SRC": "//nas/Media/wt/media", "DNS": "1.1.1.1", "TZ": "UTC",
            **env})
        return r, out
    return run


def seen(out):
    return (out / "arguments").read_text()


def settings(out):
    """What wiretrack-setup reads from the settings file."""
    r = subprocess.run(["bash", "-c", '. "$1"; printf "%s\\n" "$WT_ADMIN_PASSWORD" "$WT_MEDIA_SMB_PASS"', "sh",
                        str(out / "settings")], capture_output=True, text=True, check=True)
    return r.stdout.splitlines()


def no_password_in(text):
    for pw in (ROOT_PW, ADMIN_PW, NAS_PW, "r00t", "adm1n", "n4s"):
        assert pw not in text


def test_container_passwords_stay_out_of_the_process_list(host, tmp_path):
    r, out = host("defaults; TEMPLATE=t; create_container; configure_access; install_app")
    assert r.returncode == 0, r.stdout + r.stderr
    no_password_in(seen(out))
    assert (out / "chpasswd").read_text() == f"root:{ROOT_PW}\n"
    assert settings(out) == [ADMIN_PW, NAS_PW]
    assert (out / "settings.mode").read_text().strip() == "600"
    assert not list(tmp_path.glob("tmp.*"))  # nothing with a password left behind


@pytest.mark.parametrize("ssh", ["no", "yes"])
def test_vm_passwords_stay_out_of_cloud_init(host, ssh):
    r, out = host("defaults; create_vm", TYPE="vm", SSH=ssh)
    assert r.returncode == 0, r.stdout + r.stderr
    no_password_in(seen(out))
    cloud = (out / "cloud-init").read_text()
    no_password_in(cloud)
    assert all(isinstance(line, str) for line in yaml.safe_load(cloud)["runcmd"])
    assert "--cipassword $6$" in seen(out)
    assert settings(out) == [ADMIN_PW, NAS_PW]
    assert ("disable --now ssh" in cloud) == (ssh == "no")
    if ssh == "yes":
        assert "printf 'PermitRootLogin yes\\nPasswordAuthentication yes\\n' >/etc/ssh/" in cloud


def test_a_changed_vm_image_is_refused(host):
    r, out = host("defaults; create_vm", TYPE="vm", IMAGE_SUM="0" * 128)
    assert r.returncode != 0 and "checksum" in r.stdout
    assert "qm create" not in seen(out)


def test_nas_scan_uses_a_private_file(host, tmp_path):
    r, out = host('defaults; smb_verify MEDIA_SRC; echo "[$SMB_LIST] $MEDIA_SRC"', SMB_USER="OFFICE\\nas",
                  MEDIA_SRC="//nas/media/wt/media")
    assert r.returncode == 0, r.stdout + r.stderr
    assert "[Media\tFamily photos] //nas/Media/wt/media" in r.stdout
    no_password_in(seen(out))
    assert (out / "smb-login").read_text() == f"domain=OFFICE\nusername=nas\npassword={NAS_PW}\n"
    assert (out / "smb-login.mode").read_text().strip() == "600"
    assert not list(tmp_path.glob("tmp.*"))


def test_nas_scan_says_when_the_password_is_wrong(host):
    r, _ = host('defaults; smb_shares nas || echo "error: $SMB_ERROR"', SMB_PASS="wrong")
    assert "error: login" in r.stdout
