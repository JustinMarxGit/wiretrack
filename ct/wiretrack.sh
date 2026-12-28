#!/usr/bin/env bash
# Creates a WireTrack server (Debian LXC or VM) on a Proxmox VE host. Run on the host as root:
#
#   bash -c "$(curl -fsSL https://raw.githubusercontent.com/JustinMarxGit/wiretrack/main/ct/wiretrack.sh)"
#
# It asks a few questions (admin account, where photos/videos and backups go, the public
# address), creates the LXC or VM and installs everything unattended. Default settings only
# ask those; Advanced settings walk through every container/VM option too.
# Any option can be preset as an environment variable, which skips its question:
#
#   MODE=advanced|default  TYPE=lxc|vm  CTID  HN  PW  OS_VERSION  DISK  CORES  RAM  STORAGE  TEMPLATE_STORAGE
#   DB_STORAGE (separate drive for the database, LXC only; empty = same as STORAGE)  DB_DISK (GB)
#   BRG  NET (dhcp or IP/CIDR)  GATE  IPV6 (auto|dhcp|none|IP/CIDR)  GATE6  DNS  SD  MAC  VLAN  MTU
#   SSH (yes|no)  SSH_KEY (path to a public key file)  TAGS (a;b, or empty for none)  PORT  TZ  VERBOSE (yes|no)
#   ADMIN_USER  ADMIN_PASSWORD  ADMIN_EMAIL
#   MEDIA (smb|nfs|path|local)  MEDIA_SRC (//nas/share/folder/media, server:/export, or /path; for smb,
#   leaving it out asks for the NAS address and lists its shares)
#   BACKUP (same|smb|nfs|path|local|none; same = the photos share)  BACKUP_SRC  SMB_USER  SMB_PASS  BASE_URL  PROXY
#
#   Better leave PW, ADMIN_PASSWORD and SMB_PASS out and type them when it asks: a command line with a password in
#   it stays in your shell history.
#
#   e.g.  TYPE=vm CTID=120 NET=192.168.1.50/24 GATE=192.168.1.1 bash -c "$(curl -fsSL …/ct/wiretrack.sh)"
set -Eeuo pipefail
# pct exec passes the host's locale on; C.UTF-8 exists everywhere (en_US.UTF-8 may not in the guest)
export LANG=C.UTF-8 LC_ALL=C.UTF-8
unset LANGUAGE

REPO="${WIRETRACK_REPO:-JustinMarxGit/wiretrack}"
RAW="https://raw.githubusercontent.com/$REPO/main"

YW=$'\e[33m' GN=$'\e[1;92m' RD=$'\e[01;31m' BL=$'\e[36m' DGN=$'\e[32m' CL=$'\e[m' BOLD=$'\e[1m'
CM="${GN}✓${CL}" CROSS="${RD}✗${CL}" HOLD="-"
BACKTITLE="Proxmox VE · WireTrack"

header() {
    clear
    cat <<'EOF'
           _          _                  _
 __      _(_)_ __ ___| |_ _ __ __ _  ___| | __
 \ \ /\ / / | '__/ _ \ __| '__/ _` |/ __| |/ /
  \ V  V /| | | |  __/ |_| | | (_| | (__|   <
   \_/\_/ |_|_|  \___|\__|_|  \__,_|\___|_|\_\   tickets and inventory for installers

EOF
}

spinner_pid=""
msg_info() {
    local msg="$1"
    printf " %s %s" "$HOLD" "${YW}${msg}${CL}"
    if [[ ${VERBOSE:-no} != yes && -t 1 ]]; then
        (while :; do for c in '⠋' '⠙' '⠹' '⠸' '⠼' '⠴' '⠦' '⠧' '⠇' '⠏'; do printf "\r %s %s" "$c" "${YW}${msg}${CL}"; sleep 0.1; done; done) &
        spinner_pid=$!
    else
        echo
    fi
}
stop_spinner() { [[ -n $spinner_pid ]] && kill "$spinner_pid" 2>/dev/null && wait "$spinner_pid" 2>/dev/null; spinner_pid=""; true; }
msg_ok() { stop_spinner; printf "\r\e[K %s %s\n" "$CM" "${GN}$1${CL}"; }
msg_error() { stop_spinner; printf "\r\e[K %s %s\n" "$CROSS" "${RD}$1${CL}"; }
msg_warn() { stop_spinner; printf "\r\e[K %s %s\n" "${YW}!${CL}" "${YW}$1${CL}"; }

LOG="$(mktemp /tmp/wiretrack-XXXXXX.log)"  # a new file only root can read, not a name someone could guess
CREATED=""
SECRET_FILE=""
# A file with passwords in it never outlives the script, however it ends
trap '[[ -z $SECRET_FILE ]] || rm -f "$SECRET_FILE"; [[ -s $LOG ]] || rm -f "$LOG"' EXIT
STEP="starting"
on_error() {
    local code=$? line=$1
    trap - ERR
    msg_error "Failed while: $STEP (line $line, exit $code)"
    echo -e "   Log: ${BL}$LOG${CL}"
    if [[ -n $CREATED ]] && whiptail --backtitle "$BACKTITLE" --title "Install failed" --yesno \
        "Creating WireTrack failed while: $STEP.\n\nRemove the half-built container $CREATED?" 12 64; then
        if [[ ${TYPE:-lxc} == vm ]]; then
            qm stop "$CREATED" &>/dev/null || true
            qm destroy "$CREATED" --purge &>/dev/null || true
        else
            pct stop "$CREATED" &>/dev/null || true
            pct destroy "$CREATED" --purge &>/dev/null || true
        fi
        echo -e " ${CM} Removed container $CREATED"
    fi
    exit "$code"
}
trap 'on_error $LINENO' ERR
on_interrupt() {
    stop_spinner
    echo
    if [[ -n $CREATED ]]; then
        echo -e " ${YW}Stopped.${CL} Container $CREATED was left in place. Either remove it:"
        echo "     pct stop $CREATED; pct destroy $CREATED --purge"
        echo "   or finish the install inside it (once its network works):"
        echo "     pct exec $CREATED -- bash -c \"curl -fsSL $RAW/install/install.sh | WIRETRACK_PORT=${PORT:-8000} bash\""
        echo "   (for a VM, qm destroy $CREATED --purge)"
    fi
    exit 130
}
trap on_interrupt INT
run() { if [[ ${VERBOSE:-no} == yes ]]; then "$@"; else "$@" >>"$LOG" 2>&1; fi; }

# Preflight --------------------------------------------------------------------

preflight() {
    [[ $EUID -eq 0 ]] || { msg_error "Run this script as root on the Proxmox host."; exit 1; }
    command -v pveversion >/dev/null || { msg_error "This isn't a Proxmox VE host (pveversion not found)."; exit 1; }
    [[ "$(dpkg --print-architecture)" == amd64 ]] || { msg_error "Only amd64 hosts are supported."; exit 1; }
    command -v whiptail >/dev/null || { msg_error "whiptail is missing: apt install whiptail"; exit 1; }
    command -v smbclient >/dev/null || { msg_error "smbclient is missing: apt install smbclient"; exit 1; }
    curl -fsS --max-time 10 https://github.com >/dev/null || { msg_error "No internet access from the host (github.com unreachable)."; exit 1; }
}

# Settings --------------------------------------------------------------------

# Remembers which options came from the environment, so their dialogs are skipped
PRESET=" "
for v in TYPE DB_STORAGE DB_DISK ADMIN_USER ADMIN_PASSWORD ADMIN_EMAIL MEDIA MEDIA_SRC BACKUP BACKUP_SRC SMB_USER SMB_PASS BASE_URL PROXY CTID HN PW OS_VERSION DISK CORES RAM STORAGE TEMPLATE_STORAGE BRG NET GATE IPV6 GATE6 DNS SD MAC VLAN MTU SSH SSH_KEY TAGS PORT TZ VERBOSE; do
    [[ -n ${!v+x} ]] && PRESET+="$v "
done
preset() { [[ $PRESET == *" $1 "* ]]; }

storages() { pvesm status -content "$1" 2>/dev/null | awk 'NR>1 {print $1}'; }

defaults() {
    CTID="${CTID:-$(pvesh get /cluster/nextid)}"
    HN="${HN:-wiretrack}"
    PW="${PW:-}"
    OS_VERSION="${OS_VERSION:-newest}"
    TYPE="${TYPE:-lxc}"
    DISK="${DISK:-16}"
    DB_STORAGE="${DB_STORAGE:-}"
    DB_DISK="${DB_DISK:-16}"
    ADMIN_USER="${ADMIN_USER:-admin}"
    ADMIN_PASSWORD="${ADMIN_PASSWORD:-}"
    ADMIN_EMAIL="${ADMIN_EMAIL:-}"
    MEDIA="${MEDIA:-smb}"
    MEDIA_SRC="${MEDIA_SRC:-}"
    BACKUP="${BACKUP:-same}"
    BACKUP_SRC="${BACKUP_SRC:-}"
    SMB_USER="${SMB_USER:-}"
    SMB_PASS="${SMB_PASS:-}"
    BASE_URL="${BASE_URL:-}"
    PROXY="${PROXY:-}"
    CORES="${CORES:-2}"
    RAM="${RAM:-2048}"
    local s
    s="$(storages rootdir)"
    STORAGE="${STORAGE:-$(grep -qx local-lvm <<<"$s" && echo local-lvm || head -n1 <<<"$s")}"
    s="$(storages vztmpl)"
    TEMPLATE_STORAGE="${TEMPLATE_STORAGE:-$(grep -qx local <<<"$s" && echo local || head -n1 <<<"$s")}"
    BRG="${BRG:-vmbr0}"
    NET="${NET:-dhcp}"
    GATE="${GATE:-}"
    IPV6="${IPV6:-auto}"
    GATE6="${GATE6:-}"
    DNS="${DNS:-}"
    DNS_NOTE=""
    # "Same as host" copies the host's resolv.conf into the container. A Tailscale
    # address (100.64.0.0/10, e.g. MagicDNS or a tailnet Pi-hole) or a local stub
    # (127.x) only works on the host itself, so use public DNS instead.
    if [[ -z $DNS ]] && ! preset DNS; then
        local unreachable
        unreachable="$(host_only_dns)"
        if [[ -n $unreachable ]]; then
            DNS="1.1.1.1 8.8.8.8"
            DNS_NOTE="the host's DNS ($unreachable) only works on the host, e.g. Tailscale"
        fi
    fi
    SD="${SD:-}"
    MAC="${MAC:-}"
    VLAN="${VLAN:-}"
    MTU="${MTU:-}"
    SSH="${SSH:-no}"
    SSH_KEY="${SSH_KEY:-}"
    TAGS="${TAGS-wiretrack}"  # set but empty (TAGS=) means no tags
    PORT="${PORT:-8000}"
    TZ="${TZ:-$(cat /etc/timezone 2>/dev/null || timedatectl show -p Timezone --value 2>/dev/null || echo Etc/UTC)}"
    VERBOSE="${VERBOSE:-no}"
}

# Prints the host's nameservers that a container can't use (Tailscale CGNAT range or loopback)
host_only_dns() {
    awk '/^nameserver/ {print $2}' "${HOST_RESOLV_CONF:-/etc/resolv.conf}" 2>/dev/null |
        grep -E '^(127\.|100\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.|::1$|fd7a:115c:a1e0:)' | paste -sd' ' || true
}

valid_ipv4_cidr() { [[ $1 =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}/([0-9]|[12][0-9]|3[0-2])$ ]] && valid_octets "${1%/*}"; }
valid_ipv4() { [[ $1 =~ ^([0-9]{1,3}\.){3}[0-9]{1,3}$ ]] && valid_octets "$1"; }
valid_octets() { local IFS=.; for o in $1; do ((o <= 255)) || return 1; done; }
id_taken() { pct status "$1" &>/dev/null || qm status "$1" &>/dev/null; }

# whiptail helpers: OK=0, Back (cancel)=1, Esc=255 → exit
ask() { # ask VAR "Title" "Prompt"
    local var=$1 out
    out="$(whiptail --backtitle "$BACKTITLE" --title "$2" --cancel-button Back --inputbox "$3" 10 70 "${!var}" 3>&1 1>&2 2>&3)" || return $?
    printf -v "$var" '%s' "$out"
}
choose() { # choose VAR "Title" "Prompt" tag desc ...
    local var=$1 title=$2 prompt=$3 out
    shift 3
    out="$(whiptail --backtitle "$BACKTITLE" --title "$title" --cancel-button Back --default-item "${!var}" \
        --menu "$prompt" 18 72 8 "$@" 3>&1 1>&2 2>&3)" || return $?
    printf -v "$var" '%s' "$out"
}
bad() { whiptail --backtitle "$BACKTITLE" --title "Invalid value" --msgbox "$1" 9 64; }

# Each step returns 0 (next), 1 (back) or 2 (ask again after an invalid value)
step_ctid() {
    preset CTID && return 0
    ask CTID "Container ID" "Container ID (must be unused):" || return 1
    [[ $CTID =~ ^[0-9]+$ ]] && ((CTID >= 100)) || { bad "The ID must be a number of 100 or more."; return 2; }
    ! id_taken "$CTID" || { bad "ID $CTID is already used by another container or VM."; return 2; }
}
step_hostname() {
    preset HN && return 0
    ask HN "Hostname" "Hostname:" || return 1
    [[ $HN =~ ^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$ ]] || { bad "Use lowercase letters, digits and dashes."; return 2; }
}
step_password() {
    preset PW && return 0
    local a b
    a="$(whiptail --backtitle "$BACKTITLE" --title "Root password" --cancel-button Back --passwordbox \
        "Root password for the container.\nLeave blank for automatic console login (no password)." 11 70 3>&1 1>&2 2>&3)" || return 1
    if [[ -n $a ]]; then
        b="$(whiptail --backtitle "$BACKTITLE" --title "Root password" --passwordbox "Repeat the password:" 9 70 3>&1 1>&2 2>&3)" || return 2
        [[ $a == "$b" ]] || { bad "The passwords don't match."; return 2; }
        ((${#a} >= 5)) || { bad "Use at least 5 characters (a Proxmox requirement)."; return 2; }
    fi
    PW="$a"
}
step_os() {
    preset OS_VERSION && return 0
    choose OS_VERSION "Debian version" "Container OS:" newest "Newest Debian available (recommended)" 13 "Debian 13 (trixie)" 12 "Debian 12 (bookworm)" || return 1
}
step_resources() {
    preset DISK || { ask DISK "Disk size" "System disk size in GB (holds the database unless you give it its own drive):" || return 1; }
    [[ $DISK =~ ^[0-9]+$ ]] && ((DISK >= 8)) || { bad "Disk must be at least 8 GB."; return 2; }
    preset CORES || { ask CORES "CPU cores" "CPU cores:" || return 1; }
    [[ $CORES =~ ^[0-9]+$ ]] && ((CORES >= 1)) || { bad "Cores must be 1 or more."; return 2; }
    preset RAM || { ask RAM "Memory" "RAM in MB:" || return 1; }
    [[ $RAM =~ ^[0-9]+$ ]] && ((RAM >= 1024)) || { bad "RAM must be at least 1024 MB."; return 2; }
}
step_storage() {
    local items=() s
    if ! preset STORAGE; then
        for s in $(storages rootdir); do items+=("$s" ""); done
        ((${#items[@]} > 2)) && { choose STORAGE "Storage" "Drive (storage) for the system disk:" "${items[@]}" || return 1; }
    fi
    if [[ $TYPE == lxc ]] && ! preset DB_STORAGE; then
        items=("" "Same drive as the system disk")
        for s in $(storages rootdir); do items+=("$s" ""); done
        choose DB_STORAGE "Database drive" "Drive for the database (its own disk, mounted at /var/lib/postgresql).\nA local SSD is best; never a network share." "${items[@]}" || return 1
        if [[ -n $DB_STORAGE ]] && ! preset DB_DISK; then
            ask DB_DISK "Database disk" "Database disk size in GB:" || return 1
        fi
        [[ -z $DB_STORAGE ]] || { [[ $DB_DISK =~ ^[0-9]+$ ]] && ((DB_DISK >= 2)); } || { bad "The database disk must be at least 2 GB."; return 2; }
    fi
    if [[ $TYPE == lxc ]] && ! preset TEMPLATE_STORAGE; then
        items=()
        for s in $(storages vztmpl); do items+=("$s" ""); done
        ((${#items[@]} > 2)) && { choose TEMPLATE_STORAGE "Template storage" "Storage for the Debian template:" "${items[@]}" || return 1; }
    fi
    [[ -n $STORAGE && -n $TEMPLATE_STORAGE ]] || { bad "No storage found for containers or templates."; return 1; }
}
step_bridge() {
    preset BRG && return 0
    local items=() b
    for b in $(ip -o link show type bridge | awk -F': ' '{print $2}' | sed 's/@.*//' | sort); do items+=("$b" ""); done
    ((${#items[@]})) || items=(vmbr0 "")
    choose BRG "Network bridge" "Bridge:" "${items[@]}" || return 1
}
step_ipv4() {
    if ! preset NET; then
        local mode
        mode="$( [[ $NET == dhcp ]] && echo dhcp || echo static)"
        choose mode "IPv4" "How does the container get its IPv4 address?" dhcp "DHCP (automatic)" static "Static address" || return 1
        if [[ $mode == static ]]; then
            [[ $NET == dhcp ]] && NET=""
            ask NET "Static IPv4" "Address with prefix, e.g. 192.168.1.50/24:" || return 1
            valid_ipv4_cidr "$NET" || { bad "\"$NET\" isn't an address like 192.168.1.50/24."; NET=dhcp; return 2; }
        else
            NET=dhcp
        fi
    fi
    if [[ $NET != dhcp ]]; then
        if ! preset GATE; then
            [[ -n $GATE ]] || GATE="$(sed -E 's#^([0-9]+\.[0-9]+\.[0-9]+)\.[0-9]+/.*#\1.1#' <<<"$NET")"
            ask GATE "Gateway" "IPv4 gateway:" || return 1
        fi
        valid_ipv4 "$GATE" || { bad "\"$GATE\" isn't a valid gateway address."; return 2; }
    else
        GATE=""
    fi
}
step_ipv6() {
    preset IPV6 || { choose IPV6 "IPv6" "IPv6:" auto "SLAAC (automatic)" dhcp "DHCPv6" none "No IPv6" static "Static address" || return 1; }
    if [[ $IPV6 == static ]]; then
        IPV6=""
        ask IPV6 "Static IPv6" "IPv6 address with prefix, e.g. fd00::50/64:" || return 1
        ask GATE6 "IPv6 gateway" "IPv6 gateway (optional):" || return 1
    fi
    [[ $IPV6 =~ ^(auto|dhcp|none)$ || $IPV6 =~ ^[0-9a-fA-F:]+/[0-9]{1,3}$ ]] || { bad "\"$IPV6\" isn't a valid IPv6 setting."; IPV6=auto; return 2; }
}
step_dns() {
    local prompt="DNS servers, separated by spaces (blank = same as the Proxmox host):"
    [[ -n $DNS_NOTE ]] && prompt+="\n\nPre-filled because $DNS_NOTE."
    preset DNS || { ask DNS "DNS server" "$prompt" || return 1; }
    local ns
    for ns in $DNS; do
        valid_ipv4 "$ns" || [[ $ns =~ ^[0-9a-fA-F:]+$ ]] || { bad "\"$ns\" isn't an IP address."; return 2; }
    done
    if [[ -z $DNS && -n "$(host_only_dns)" ]]; then
        bad "The host's DNS ($(host_only_dns)) only works on the host (Tailscale or a local resolver), so the container couldn't resolve names. Enter a DNS server, e.g. your router or 1.1.1.1."
        return 2
    fi
    preset SD || { ask SD "DNS search domain" "DNS search domain (blank = same as the host):" || return 1; }
}
step_link() {
    preset MAC || { ask MAC "MAC address" "MAC address (blank = random):" || return 1; }
    [[ -z $MAC || $MAC =~ ^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$ ]] || { bad "Use the form AA:BB:CC:DD:EE:FF."; return 2; }
    preset VLAN || { ask VLAN "VLAN" "VLAN tag (blank = none):" || return 1; }
    [[ -z $VLAN ]] || { [[ $VLAN =~ ^[0-9]+$ ]] && ((VLAN >= 1 && VLAN <= 4094)); } || { bad "VLAN must be 1-4094."; return 2; }
    preset MTU || { ask MTU "MTU" "MTU (blank = default):" || return 1; }
    [[ -z $MTU ]] || { [[ $MTU =~ ^[0-9]+$ ]] && ((MTU >= 576 && MTU <= 65520)); } || { bad "MTU must be 576-65520."; return 2; }
}
step_ssh() {
    preset SSH || { choose SSH "SSH" "Allow root login over SSH?" no "No (use the Proxmox console)" yes "Yes" || return 1; }
    if [[ $SSH == yes ]] && ! preset SSH_KEY; then
        ask SSH_KEY "SSH key" "Path to a public key file on this host to authorize (optional):" || return 1
        [[ -z $SSH_KEY || -f $SSH_KEY ]] || { bad "$SSH_KEY doesn't exist."; return 2; }
    fi
    [[ $SSH == yes && -z $PW && -z $SSH_KEY ]] && { bad "SSH needs a root password or a key. Set a password or add a key."; return 2; }
    return 0
}
step_app() {
    preset PORT || { ask PORT "Server port" "Port WireTrack listens on (your reverse proxy points here):" || return 1; }
    [[ $PORT =~ ^[0-9]+$ ]] && ((PORT >= 1 && PORT <= 65535)) || { bad "Port must be 1-65535."; return 2; }
    preset TZ || { ask TZ "Timezone" "Timezone (e.g. Europe/London):" || return 1; }
    [[ -f /usr/share/zoneinfo/$TZ ]] || { bad "Unknown timezone \"$TZ\"."; return 2; }
}
step_tags() {
    preset TAGS && return 0
    local out
    out="$(whiptail --backtitle "$BACKTITLE" --title "Container tags" --cancel-button Back --inputbox \
        "Proxmox tags for this container, separated by semicolons.\nLeave empty for no tags." 11 70 "$TAGS" 3>&1 1>&2 2>&3)" || return 1
    out="$(tr -d '[:space:]' <<<"$out" | tr ',' ';' | sed 's/;;*/;/g; s/^;//; s/;$//')"
    local tag_pattern='^[A-Za-z0-9_;-]*$'
    [[ $out =~ $tag_pattern ]] || { bad "Tags can only contain letters, numbers, - and _ (separate them with ;)."; return 2; }
    TAGS="$out"
}
step_verbose() {
    preset VERBOSE && return 0
    choose VERBOSE "Verbose mode" "Show full apt/pip output while installing?" no "No, show progress only" yes "Yes" || return 1
}
step_type() {
    preset TYPE && return 0
    choose TYPE "LXC or VM" "Run WireTrack in:" lxc "An LXC container (lighter, recommended)" vm "A virtual machine (fully isolated)" || return 1
}

# WireTrack's own questions, asked in both default and advanced mode ----------------------------

wt_admin() {
    preset ADMIN_USER || { ask ADMIN_USER "Admin account" "Username for the global admin.\nIt can do everything and can never be removed or locked out of." || return 1; }
    [[ $ADMIN_USER =~ ^[a-z0-9][a-z0-9._-]{1,30}[a-z0-9]$ ]] || { bad "Use 3-32 lowercase letters, digits, dots, dashes or underscores."; return 2; }
    if ! preset ADMIN_PASSWORD; then
        local a b
        a="$(whiptail --backtitle "$BACKTITLE" --title "Admin password" --cancel-button Back --passwordbox \
            "Password for $ADMIN_USER (at least 10 characters).\nYou'll also set up two-step sign-in the first time you sign in." 11 70 3>&1 1>&2 2>&3)" || return 1
        b="$(whiptail --backtitle "$BACKTITLE" --title "Admin password" --passwordbox "Repeat the password:" 9 70 3>&1 1>&2 2>&3)" || return 2
        [[ $a == "$b" ]] || { bad "The passwords don't match."; return 2; }
        ADMIN_PASSWORD="$a"
    fi
    # Same rules as the server, so the install can't fail at the very end
    local why=""
    ((${#ADMIN_PASSWORD} >= 10)) || why="Use at least 10 characters."
    [[ -z $why && ${ADMIN_PASSWORD,,} == *"${ADMIN_USER,,}"* ]] && why="Don't put the username in the password."
    [[ -z $why && $(printf '%s' "$ADMIN_PASSWORD" | fold -w1 | sort -u | wc -l) -lt 4 ]] && why="That password is too easy to guess."
    case ${ADMIN_PASSWORD,,} in
        password1 | password12 | password123 | 1234567890 | 12345678910 | qwertyuiop | iloveyou12 | letmein123 | welcome123 | \
            admin12345 | administrator | changeme123 | wiretrack1 | wiretrack123 | electrician | qwerty1234 | abc1234567)
            why="That password is too easy to guess." ;;
    esac
    [[ -z $why ]] || { bad "$why"; preset ADMIN_PASSWORD && exit 1; ADMIN_PASSWORD=""; return 2; }
    preset ADMIN_EMAIL || { ask ADMIN_EMAIL "Admin email" "Admin email (optional):" || return 1; }
}
wt_media() {
    if ! preset MEDIA; then
        choose MEDIA "Photos and videos" "Where should WireTrack keep photos and videos?" smb "Samba / Windows share on a NAS" \
            nfs "NFS export" path "A folder (e.g. a mount point you add yourself)" local "The server's own disk" || return 1
    fi
    if [[ $MEDIA == smb ]]; then
        if preset MEDIA_SRC; then smb_login && smb_verify MEDIA_SRC; else smb_find MEDIA_SRC media; fi
        return
    fi
    wt_source MEDIA MEDIA_SRC "photos and videos" "media"
}
wt_backup() {
    if ! preset BACKUP; then
        local items=()
        [[ $MEDIA == smb ]] && items+=(same "Same NAS share: //$SMB_HOST/$SMB_SHARE/${SMB_FOLDER:-wiretrack}/backups")
        items+=(smb "A different Samba share" nfs "NFS export" path "A folder" local "The server's own disk (not a real backup)"
            none "No backups")
        [[ $MEDIA != smb && $BACKUP == same ]] && BACKUP=smb
        choose BACKUP "Backups" "Where should nightly backups go?\n(The database runs on the server's own disk; backups put a copy on your NAS.)" \
            "${items[@]}" || return 1
    fi
    case $BACKUP in
        none) return 0 ;;
        same) BACKUP_SRC="//$SMB_HOST/$SMB_SHARE/${SMB_FOLDER:-wiretrack}/backups"; return 0 ;;
        smb)
            if preset BACKUP_SRC; then smb_login && smb_verify BACKUP_SRC; else smb_find BACKUP_SRC backups; fi
            return ;;
    esac
    wt_source BACKUP BACKUP_SRC "backups" "backups"
}
wt_source() { # wt_source KINDVAR SRCVAR label folder (NFS and folders)
    local kind=${!1} srcvar=$2 label=$3 folder=$4
    case $kind in
        nfs)
            preset "$srcvar" || { ask "$srcvar" "NFS export" "Export and folder for $label, e.g. 192.168.1.10:/export/wiretrack/$folder" || return 1; }
            [[ ${!srcvar} == *:/* ]] || { bad "Use the form server:/export/folder"; return 2; } ;;
        path)
            preset "$srcvar" || { ask "$srcvar" "Folder" "Full path inside the server for $label:" || return 1; }
            [[ ${!srcvar} == /* ]] || { bad "Use a full path starting with /"; return 2; } ;;
        local) ;;
    esac
}

# Samba: the NAS address and a login is all it takes. Proxmox's own share scan lists the
# shares to pick from, and the install creates <folder>/media and <folder>/backups on it.
SMB_HOST="" SMB_SHARE="" SMB_FOLDER=""

smb_login() {
    preset SMB_USER || { ask SMB_USER "NAS login" "Username on the NAS:" || return 1; }
    [[ -n $SMB_USER ]] || { bad "Enter the username."; return 2; }
    if [[ -z $SMB_PASS ]]; then
        SMB_PASS="$(whiptail --backtitle "$BACKTITLE" --title "NAS login" --cancel-button Back --passwordbox \
            "Password for $SMB_USER:" 9 70 3>&1 1>&2 2>&3)" || return 1
    fi
}

# Sets SMB_LIST to "share<TAB>description" lines; returns 1 (with SMB_ERROR set) if the NAS says no.
# Call it directly, not in $(…): what it sets would be lost there
smb_shares() { # smb_shares host
    local out rc=0 user="$SMB_USER"
    SMB_ERROR="" SMB_LIST=""
    # smbclient is what Proxmox's own share scan runs. The login goes in through a root-only file: pvesh only takes
    # the password as an argument, which every user on the host could read in the process list
    SECRET_FILE="$(mktemp)"
    [[ $user != *\\* ]] || printf 'domain=%s\n' "${user%%\\*}" >"$SECRET_FILE"  # DOMAIN\name
    printf 'username=%s\npassword=%s\n' "${user#*\\}" "$SMB_PASS" >>"$SECRET_FILE"
    out="$(timeout 40 smbclient -A "$SECRET_FILE" -m SMB3 -d 0 -g -L "//$1" 2>&1)" || rc=$?
    rm -f "$SECRET_FILE"
    if ((rc)) && [[ $out != *Disk\|* ]]; then
        case $out in
            *LOGON_FAILURE* | *ACCESS_DENIED* | *WRONG_PASSWORD* | *ACCOUNT_*) SMB_ERROR=login ;;
            *) SMB_ERROR="${out:0:300}"; [[ -n $SMB_ERROR ]] || SMB_ERROR="no answer" ;;
        esac
        return 1
    fi
    SMB_LIST="$(awk -F'|' '$1 == "Disk" && $2 !~ /\$$/ {print $2 "\t" $3}' <<<"$out")"
}

smb_find() { # smb_find SRCVAR subfolder
    local srcvar=$1 sub=$2
    [[ -n $SMB_HOST ]] || SMB_HOST="${NAS_GUESS:-}"
    ask SMB_HOST "NAS address" "IP address (or name) of your NAS, e.g. 192.168.1.10:" || return 1
    SMB_HOST="${SMB_HOST#smb://}"
    SMB_HOST="${SMB_HOST#//}"
    SMB_HOST="${SMB_HOST%%/*}"
    [[ $SMB_HOST =~ ^[A-Za-z0-9.:_-]+$ ]] || { bad "Enter just the address, e.g. 192.168.1.10"; return 2; }
    smb_login || return
    msg_info "Looking for shares on $SMB_HOST"
    if ! smb_shares "$SMB_HOST"; then
        stop_spinner; printf '\r\e[K'
        if [[ $SMB_ERROR == login ]]; then
            bad "$SMB_HOST refused the username or password for $SMB_USER."
            SMB_PASS=""
        else
            bad "Couldn't list the shares on $SMB_HOST:\n$SMB_ERROR"
        fi
        return 2
    fi
    stop_spinner; printf '\r\e[K'
    local items=() name desc
    while IFS=$'\t' read -r name desc; do
        [[ -n $name ]] && items+=("$name" "${desc:- }")
    done <<<"$SMB_LIST"
    if ((${#items[@]})); then
        SMB_SHARE="${SMB_SHARE:-${items[0]}}"
        choose SMB_SHARE "Pick a share" "Shares on $SMB_HOST. WireTrack makes its own folder inside the one you pick:" "${items[@]}" || return 1
    else
        ask SMB_SHARE "Share" "No shares were listed on $SMB_HOST. Share name:" || return 1
    fi
    [[ -n $SMB_FOLDER ]] || SMB_FOLDER=wiretrack
    ask SMB_FOLDER "Folder" "Folder on //$SMB_HOST/$SMB_SHARE for WireTrack (made for you, with \"media\" and \"backups\" inside):" || return 1
    SMB_FOLDER="${SMB_FOLDER#/}"
    SMB_FOLDER="${SMB_FOLDER%/}"
    printf -v "$srcvar" '%s' "//$SMB_HOST/$SMB_SHARE${SMB_FOLDER:+/$SMB_FOLDER}/$sub"
}

# For a share given in full (MEDIA_SRC/BACKUP_SRC preset): check it exists, fix its spelling
smb_verify() { # smb_verify SRCVAR
    local srcvar=$1 src host share exact
    src="${!srcvar//\\//}"
    src="${src#smb:}"
    src="${src#//}"
    host="${src%%/*}"
    share="${src#*/}"
    share="${share%%/*}"
    smb_shares "$host" || {
        [[ $SMB_ERROR == login ]] && { bad "$host refused the username or password for $SMB_USER."; exit 1; }
        return 0  # can't scan from here; the install checks it again
    }
    exact="$(cut -f1 <<<"$SMB_LIST" | grep -Fxi -- "$share" | head -n1 || true)"
    [[ -n $exact ]] || { bad "There's no share called \"$share\" on $host. Shares there: $(cut -f1 <<<"$SMB_LIST" | paste -sd, | sed 's/,/, /g')"; exit 1; }
    SMB_HOST="$host" SMB_SHARE="$exact"
    local rest="${src#"$host/$share"}"
    SMB_FOLDER="${rest#/}"
    SMB_FOLDER="${SMB_FOLDER%/*}"
    printf -v "$srcvar" '%s' "//$host/$exact$rest"
}

wt_address() {
    preset BASE_URL || { ask BASE_URL "Public address" "The address phones will use, through your reverse proxy.\nExample: https://wiretrack.example.com\nLeave blank to set it later (wiretrack-setup)." || return 1; }
    [[ -z $BASE_URL || $BASE_URL =~ ^https?://[^/]+/?$ ]] || { bad "Use the form https://wiretrack.example.com"; return 2; }
    BASE_URL="${BASE_URL%/}"
    if [[ -n $BASE_URL ]] && ! preset PROXY; then
        ask PROXY "Reverse proxy" "IP address of your reverse proxy (it may pass on the phone's real address):" || return 1
    fi
    [[ -z $PROXY || $PROXY =~ ^[0-9a-fA-F.:,*]+$ ]] || { bad "Use an IP address, or several separated by commas."; return 2; }
}

wizard() { # wizard step...
    local steps=("$@") i=0 rc
    while ((i < ${#steps[@]})); do
        rc=0
        "${steps[$i]}" || rc=$?
        case $rc in
            0) i=$((i + 1)) ;;
            1) ((i == 0)) && return 1; i=$((i - 1)) ;;
            2) ;;
            *) exit 0 ;;
        esac
    done
}
app_questions() { wizard wt_admin wt_media wt_backup wt_address; }

# Settings handed to wiretrack-setup --auto inside the guest (written 0600, deleted after use)
setup_env() {
    q() { printf '%s=%q\n' "$1" "$2"; }
    q WT_ADMIN_USER "$ADMIN_USER"
    q WT_ADMIN_PASSWORD "$ADMIN_PASSWORD"
    q WT_ADMIN_EMAIL "$ADMIN_EMAIL"
    q WT_MEDIA "$MEDIA"
    q WT_BACKUP "$([[ $BACKUP == same ]] && echo smb || echo "$BACKUP")"
    local k src
    for k in MEDIA BACKUP; do
        src="${k}_SRC"
        case ${!k} in
            smb | same) q "WT_${k}_SMB" "${!src}"; q "WT_${k}_SMB_USER" "$SMB_USER"; q "WT_${k}_SMB_PASS" "$SMB_PASS" ;;
            nfs) q "WT_${k}_NFS" "${!src}" ;;
            path) q "WT_${k}_PATH" "${!src}" ;;
        esac
    done
    [[ -z $BASE_URL ]] || { q WT_BASE_URL "$BASE_URL"; q WT_TRUSTED_PROXIES "${PROXY:-127.0.0.1}"; }
}

advanced() {
    wizard step_type step_ctid step_hostname step_password step_os step_resources step_storage step_bridge \
        step_ipv4 step_ipv6 step_dns step_link step_ssh step_tags step_app step_verbose
}

summary() {
    local net6="$IPV6"
    [[ -n $GATE6 ]] && net6+=" via $GATE6"
    cat <<EOF
Type:           $([[ $TYPE == vm ]] && echo "virtual machine" || echo "LXC container (privileged, so it can mount NAS shares)")
ID:             $CTID
Hostname:       $HN
Root password:  $([[ -n $PW ]] && echo set || echo "none (console autologin)")
OS:             Debian $OS_VERSION
Disk / CPU / RAM: ${DISK} GB / $CORES cores / $RAM MB
Storage:        $STORAGE$([[ $TYPE == lxc ]] && echo " (templates: $TEMPLATE_STORAGE)")
Database:       PostgreSQL on ${DB_STORAGE:-the system disk}$([[ -n $DB_STORAGE ]] && echo " (${DB_DISK} GB)")
Bridge:         $BRG${VLAN:+ (VLAN $VLAN)}${MTU:+, MTU $MTU}
IPv4:           $NET${GATE:+ via $GATE}
IPv6:           $net6
DNS:            ${DNS:-host}${SD:+, search $SD}${DNS_NOTE:+ (because $DNS_NOTE)}
MAC:            ${MAC:-random}
SSH root login: $SSH
Tags:           ${TAGS:-none}
Port:           $PORT
Timezone:       $TZ
Admin:          $ADMIN_USER${ADMIN_EMAIL:+ <$ADMIN_EMAIL>}
Photos/videos:  $MEDIA${MEDIA_SRC:+ $MEDIA_SRC}
Backups:        $BACKUP${BACKUP_SRC:+ $BACKUP_SRC}
Address:        ${BASE_URL:-set later}${PROXY:+ (proxy $PROXY)}
EOF
}

# Container creation --------------------------------------------------------------

pick_template() {
    STEP="downloading the Debian template"
    msg_info "Updating the template list"
    run pveam update
    local want="$OS_VERSION"
    [[ $want == newest ]] && want="1[2-9]"
    TEMPLATE="$(pveam available --section system | awk '{print $2}' | grep -E "^debian-${want}(\.[0-9]+)*-standard_.*_amd64\.tar\.(zst|gz|xz)$" | sort -V | tail -n1 || true)"
    [[ -n $TEMPLATE ]] || { msg_error "No Debian $OS_VERSION template found in pveam."; exit 1; }
    msg_ok "Template ${BL}$TEMPLATE${GN}"
    if ! grep -q "$TEMPLATE" <<<"$(pveam list "$TEMPLATE_STORAGE")"; then
        msg_info "Downloading $TEMPLATE"
        run pveam download "$TEMPLATE_STORAGE" "$TEMPLATE"
        msg_ok "Downloaded the template"
    fi
}

create_container() {
    STEP="creating the container"
    local net="name=eth0,bridge=$BRG,ip=$NET"
    [[ -n $GATE ]] && net+=",gw=$GATE"
    case "$IPV6" in
        none) ;;
        auto | dhcp) net+=",ip6=$IPV6" ;;
        *) net+=",ip6=$IPV6"; [[ -n $GATE6 ]] && net+=",gw6=$GATE6" ;;
    esac
    [[ -n $MAC ]] && net+=",hwaddr=$MAC"
    [[ -n $VLAN ]] && net+=",tag=$VLAN"
    [[ -n $MTU ]] && net+=",mtu=$MTU"

    local args=(
        --hostname "$HN" --cores "$CORES" --memory "$RAM" --swap 512
        --rootfs "$STORAGE:$DISK" --net0 "$net" --ostype debian
        --unprivileged 0 --features "nesting=1,mount=nfs;cifs" --onboot 1
        --timezone "$TZ"
    )
    # Only pass tags when there are any (an empty TAGS means no tags at all)
    [[ -n $TAGS ]] && args+=(--tags "$TAGS")
    [[ -n $DNS ]] && args+=(--nameserver "$DNS")
    [[ -n $SD ]] && args+=(--searchdomain "$SD")
    [[ -n $SSH_KEY ]] && args+=(--ssh-public-keys "$SSH_KEY")
    [[ -n $DB_STORAGE ]] && args+=(--mp0 "$DB_STORAGE:$DB_DISK,mp=/var/lib/postgresql,backup=1")

    msg_info "Creating LXC container $CTID"
    # pct extracts the template under the caller's umask. A hardened host umask (027)
    # leaves /etc at 750, and then apt (which resolves names as the _apt user) can't
    # read resolv.conf. The Proxmox GUI uses 022, so do the same.
    local prev_umask
    prev_umask="$(umask)"
    umask 022
    run pct create "$CTID" "$TEMPLATE_STORAGE:vztmpl/$TEMPLATE" "${args[@]}"
    umask "$prev_umask"
    CREATED="$CTID"
    msg_ok "Created LXC container ${BL}$CTID${GN} ($HN)"

    STEP="starting the container"
    msg_info "Starting the container"
    run pct start "$CTID" || [[ "$(pct status "$CTID" 2>/dev/null)" == "status: running" ]]
    local i
    for i in {1..10}; do
        [[ "$(pct status "$CTID" 2>/dev/null)" == "status: running" ]] && break
        sleep 1
    done
    [[ "$(pct status "$CTID" 2>/dev/null)" == "status: running" ]] ||
        { msg_error "Container $CTID was created but won't start. See: pct start $CTID --debug"; false; }
    msg_ok "Started the container"

    wait_for_ip
    check_connectivity
    fix_container_os
    check_dns
}

# Runs a command in the container with a time limit, so nothing can hang the script
cexec() { timeout "$1" pct exec "$CTID" -- "${@:2}"; }

# Same approach as the community scripts: poll for an address (IPv4, else IPv6),
# quickly at first and then less often, for up to about two minutes.
wait_for_ip() {
    STEP="waiting for an IP address"
    msg_info "Waiting for the container network"
    local i
    IP=""
    for i in {1..60}; do
        IP="$(cexec 10 ip -4 addr show dev eth0 2>/dev/null | awk '/inet / {print $2}' | cut -d/ -f1 | head -n1 || true)"
        [[ -n $IP ]] || IP="$(cexec 10 ip -6 addr show dev eth0 scope global 2>/dev/null | awk '/inet6 / {print $2}' | cut -d/ -f1 | head -n1 || true)"
        [[ -n $IP ]] && break
        if ((i <= 20)); then sleep 1; elif ((i <= 40)); then sleep 2; else sleep 3; fi
    done
    if [[ -n $IP ]]; then
        msg_ok "Network connected: ${BL}$IP"
        return 0
    fi

    msg_error "No IP address assigned to container $CTID"
    local uplinks=0 port link
    link="$(cexec 10 ip -br link show dev eth0 2>/dev/null | awk '{print $2}' || true)"
    echo "   Container network: ip=$NET${VLAN:+, VLAN $VLAN}, eth0 ${link:-missing}"
    if [[ ! -d /sys/class/net/$BRG ]]; then
        echo "   Bridge $BRG doesn't exist on this host."
    else
        for port in /sys/class/net/"$BRG"/brif/*; do
            [[ -e $port ]] || continue
            case "${port##*/}" in veth* | tap* | fwpr* | fwln*) ;; *) uplinks=$((uplinks + 1)) ;; esac
        done
        ((uplinks)) || echo "   Bridge $BRG has no uplink port, so nothing outside this host can answer on it."
    fi
    [[ $NET == dhcp ]] && echo "   No DHCP server answered on $BRG${VLAN:+ (VLAN $VLAN)}. Try a static IP under Advanced settings."
    echo "   Also check the Proxmox firewall for this container."
    false
}

# Ping first because it's fast; fall back to a TCP connect, since many networks drop ping.
# Like the community scripts, a failure here is only a warning: DNS and apt decide.
check_connectivity() {
    STEP="checking internet access"
    for _ in 1 2 3; do
        if cexec 10 ping -c 1 -W 2 1.1.1.1 &>/dev/null || cexec 10 ping -c 1 -W 2 8.8.8.8 &>/dev/null ||
            cexec 10 bash -c 'exec 3<>/dev/tcp/1.1.1.1/443' &>/dev/null || cexec 10 bash -c 'exec 3<>/dev/tcp/8.8.8.8/443' &>/dev/null; then
            msg_ok "Internet reachable"
            return 0
        fi
        sleep 2
    done
    msg_warn "IP $IP is set but the internet connectivity test failed. Continuing; check gateway ${GATE:-from DHCP} if the install fails."
}

# Fixes the community scripts apply to every Debian container before installing.
fix_container_os() {
    STEP="preparing the container OS"
    # Debian 13 templates can leave / owned by nobody
    cexec 20 bash -c '[ "$(stat -c %U /)" = root ] || chown root:root /' >>"$LOG" 2>&1 || true
    # /etc without o+x stops apt's _apt user from reading resolv.conf
    cexec 20 bash -c '[ $(( 0$(stat -c %a /etc) & 1 )) -eq 1 ] || chmod o+x /etc' >>"$LOG" 2>&1 || true
    # Nothing in wiretrack needs the boot to wait for "network online"
    cexec 20 systemctl disable -q --now systemd-networkd-wait-online.service >>"$LOG" 2>&1 || true
}

dns_works() {
    cexec 30 getent hosts deb.debian.org &>/dev/null && cexec 30 getent hosts github.com &>/dev/null
}

# If the configured resolver doesn't answer, switch to public resolvers (what the
# community scripts do) and keep them on the container so they survive reboots.
check_dns() {
    STEP="checking DNS"
    msg_info "Checking DNS"
    if dns_works; then
        msg_ok "DNS works"
        return 0
    fi
    local current
    current="$(cexec 10 awk '/^nameserver/ {print $2}' /etc/resolv.conf 2>/dev/null | paste -sd' ' || true)"
    msg_warn "DNS lookups fail with ${current:-no nameserver}; switching the container to 8.8.8.8 and 1.1.1.1"
    cexec 10 bash -c "printf 'nameserver 8.8.8.8\nnameserver 1.1.1.1\n' >/etc/resolv.conf" >>"$LOG" 2>&1 || true
    pct set "$CTID" --nameserver "8.8.8.8 1.1.1.1" >>"$LOG" 2>&1 || true
    if dns_works; then
        msg_ok "DNS works with public resolvers"
        return 0
    fi
    msg_error "DNS still fails inside the container, even with public resolvers."
    if cexec 20 getent ahostsv4 github.com &>/dev/null; then
        echo "   IPv4 (A) lookups work but IPv6 (AAAA) lookups time out; your router or firewall is dropping AAAA queries."
    else
        echo "   Something between the container and the internet is blocking DNS (UDP/TCP port 53)."
        echo "   Check the Proxmox firewall, your router's firewall, or DNS filtering such as Pi-hole or AdGuard."
    fi
    echo "   Test from the host: pct exec $CTID -- getent hosts github.com"
    false
}

configure_access() {
    STEP="setting up console and SSH access"
    msg_info "Setting up access"
    if [[ -n $PW ]]; then
        # Through stdin: "pct create --password" would show it in the host's process list
        printf 'root:%s\n' "$PW" | pct exec "$CTID" -- /usr/sbin/chpasswd >>"$LOG" 2>&1
    else
        # No password: log in automatically on the Proxmox console
        pct exec "$CTID" -- bash -c 'mkdir -p /etc/systemd/system/container-getty@1.service.d && cat >/etc/systemd/system/container-getty@1.service.d/override.conf <<EOF
[Service]
ExecStart=
ExecStart=-/sbin/agetty --autologin root --noclear --keep-baud tty%I 115200,38400,9600 \$TERM
EOF
systemctl daemon-reload; systemctl restart container-getty@1.service' >>"$LOG" 2>&1
    fi
    if [[ $SSH == yes ]]; then
        local permit=prohibit-password
        [[ -n $PW ]] && permit=yes
        pct exec "$CTID" -- bash -c "sed -i -E 's/^#?PermitRootLogin.*/PermitRootLogin $permit/' /etc/ssh/sshd_config && systemctl enable --now ssh" >>"$LOG" 2>&1
    else
        pct exec "$CTID" -- bash -c "systemctl disable --now ssh ssh.socket" >>"$LOG" 2>&1 || true
    fi
    msg_ok "Console autologin: $([[ -z $PW ]] && echo on || echo off), SSH: $SSH"
}

install_app() {
    STEP="installing WireTrack inside the container"
    msg_info "Installing WireTrack (a few minutes)"
    run pct exec "$CTID" -- env LANG=C.UTF-8 LC_ALL=C.UTF-8 bash -c "apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq curl ca-certificates"
    local verbose=0
    [[ $VERBOSE == yes ]] && verbose=1
    local envfile
    envfile="$(mktemp)"  # root-only
    SECRET_FILE="$envfile"
    setup_env >"$envfile"
    pct push "$CTID" "$envfile" /root/wt-setup.env --perms 0600
    rm -f "$envfile"
    # Fetched on the host and handed over, like the community scripts do
    local installer
    installer="$(curl -fsSL "$RAW/install/install.sh")"
    run pct exec "$CTID" -- env LANG=C.UTF-8 LC_ALL=C.UTF-8 WIRETRACK_PORT="$PORT" WIRETRACK_REPO="$REPO" TZ="$TZ" WIRETRACK_VERBOSE="$verbose" \
        WT_SETUP=auto WT_ENV_FILE=/root/wt-setup.env bash -c "$installer"
    msg_ok "Installed WireTrack"
    IP="$(pct exec "$CTID" -- hostname -I | awk '{print $1}')"
    notes pct
}

notes() { # notes pct|qm
    STEP="writing the notes"
    "$1" set "$CTID" --description "$(cat <<EOF
# WireTrack

**Server:** http://$IP:$PORT${BASE_URL:+ · **Public address:** [$BASE_URL]($BASE_URL)}

- Change storage, backups, address or reset the admin: \`wiretrack-setup\`
- Update: \`wiretrack-update\`
- Backups: \`wiretrack-backup list\` / \`wiretrack-backup restore\`
- Logs: \`journalctl -u wiretrack -f\`

Source: https://github.com/$REPO
EOF
)" >>"$LOG" 2>&1
}

# Virtual machine ---------------------------------------------------------------------------------

snippet_storage() {
    local s
    s="$(pvesm status -content snippets 2>/dev/null | awk 'NR>1 {print $1}' | head -n1)"
    if [[ -z $s ]]; then
        local content
        content="$(pvesh get /storage/local --output-format json 2>/dev/null | python3 -c 'import json,sys; print(json.load(sys.stdin).get("content",""))')"
        whiptail --backtitle "$BACKTITLE" --title "Snippets" --yesno \
            "Setting up the VM needs a cloud-init \"snippet\", and no storage allows snippets yet.\n\nAllow snippets on the \"local\" storage? (adds snippets to its content types)" 12 70 ||
            { msg_error "No snippet storage; can't configure the VM."; exit 1; }
        pvesm set local --content "${content:+$content,}snippets" >>"$LOG" 2>&1
        s=local
    fi
    echo "$s"
}

create_vm() {
    local codename=trixie ver=13
    [[ $OS_VERSION == 12 ]] && codename=bookworm ver=12
    STEP="downloading the Debian $ver cloud image"
    msg_info "Downloading the Debian $ver cloud image"
    local img="/var/tmp/wiretrack-debian-$ver-genericcloud-amd64.qcow2"
    local images="https://cloud.debian.org/images/cloud/$codename/latest" name="debian-$ver-genericcloud-amd64.qcow2" sum
    run curl -fsSL -o "$img.part" "$images/$name"
    sum="$(curl -fsSL "$images/SHA512SUMS" | awk -v name="$name" '$2 == name {print $1}')"
    [[ -n $sum && $(sha512sum "$img.part" | cut -d' ' -f1) == "$sum" ]] ||
        { rm -f "$img.part"; msg_error "The Debian image doesn't match Debian's own checksum, so it wasn't used. Try again."; exit 1; }
    mv "$img.part" "$img"
    msg_ok "Downloaded the cloud image"

    STEP="creating the virtual machine"
    msg_info "Creating VM $CTID"
    local net="virtio,bridge=$BRG"
    [[ -n $MAC ]] && net+=",macaddr=$MAC"
    [[ -n $VLAN ]] && net+=",tag=$VLAN"
    [[ -n $MTU ]] && net+=",mtu=$MTU"
    local args=(--name "$HN" --memory "$RAM" --cores "$CORES" --cpu host --net0 "$net" --scsihw virtio-scsi-single
        --agent enabled=1 --ostype l26 --serial0 socket --vga serial0 --onboot 1)
    [[ -n $TAGS ]] && args+=(--tags "$TAGS")
    run qm create "$CTID" "${args[@]}"
    CREATED="$CTID"
    run qm set "$CTID" --scsi0 "$STORAGE:0,import-from=$img,discard=on,ssd=1,iothread=1"
    run qm disk resize "$CTID" scsi0 "${DISK}G"
    run qm set "$CTID" --ide2 "$STORAGE:cloudinit" --boot order=scsi0
    local ip="ip=$NET"
    [[ -n $GATE ]] && ip+=",gw=$GATE"
    case "$IPV6" in
        none) ;;
        auto) ip+=",ip6=auto" ;;
        dhcp) ip+=",ip6=dhcp" ;;
        *) ip+=",ip6=$IPV6"; [[ -n $GATE6 ]] && ip+=",gw6=$GATE6" ;;
    esac
    run qm set "$CTID" --ciuser root --ipconfig0 "$ip"
    # Only its hash (which is what Proxmox keeps anyway): arguments show in the host's process list
    [[ -n $PW ]] && run qm set "$CTID" --cipassword "$(openssl passwd -6 -stdin <<<"$PW")"
    [[ -n $SSH_KEY ]] && run qm set "$CTID" --sshkeys "$SSH_KEY"
    [[ -n $DNS ]] && run qm set "$CTID" --nameserver "$DNS"
    [[ -n $SD ]] && run qm set "$CTID" --searchdomain "$SD"
    rm -f "$img"

    # First boot: guest agent, then the unattended install. The settings (admin and NAS passwords) aren't in here:
    # cloud-init keeps a copy of all this, and it's on the VM's cloud-init disk. They follow through the guest agent.
    local store dir
    store="$(snippet_storage)"
    dir="$(pvesm path "$store:snippets/x" | sed 's#/x$##')"
    mkdir -p "$dir"
    SNIPPET="$dir/wiretrack-$CTID.yaml"
    local verbose=0
    [[ $VERBOSE == yes ]] && verbose=1
    local ssh_setup="systemctl disable --now ssh.service ssh.socket"
    if [[ $SSH == yes ]]; then
        local permit=prohibit-password pwauth=no
        [[ -n $PW ]] && permit=yes pwauth=yes
        ssh_setup="printf 'PermitRootLogin $permit\\nPasswordAuthentication $pwauth\\n' >/etc/ssh/sshd_config.d/00-wiretrack.conf; systemctl restart ssh"
    fi
    (
        umask 077
        cat <<EOF
#cloud-config
package_update: true
packages: [qemu-guest-agent, curl, ca-certificates]
runcmd:
  - $ssh_setup
  - systemctl enable --now qemu-guest-agent
  - for i in \$(seq 1 300); do [ -f /root/wt-setup.env ] && break; sleep 2; done
  - curl -fsSL $RAW/install/install.sh -o /root/wt-install.sh
  - env WIRETRACK_PORT=$PORT WIRETRACK_REPO=$REPO TZ=$TZ WIRETRACK_VERBOSE=$verbose WT_SETUP=auto WT_ENV_FILE=/root/wt-setup.env bash /root/wt-install.sh >/var/log/wiretrack-firstboot.log 2>&1; echo \$? >/root/wt-install.status
EOF
    ) >"$SNIPPET"
    run qm set "$CTID" --cicustom "vendor=$store:snippets/wiretrack-$CTID.yaml"
    msg_ok "Created VM ${BL}$CTID${GN} ($HN)"

    STEP="starting the VM"
    run qm start "$CTID"
    msg_info "Waiting for the VM to boot"
    local i
    for i in $(seq 1 100); do
        qm guest cmd "$CTID" ping &>/dev/null && break
        sleep 3
    done
    qm guest cmd "$CTID" ping &>/dev/null || { msg_error "The VM didn't come up (no guest agent after 5 minutes). Check its console: qm terminal $CTID"; false; }
    msg_ok "VM is up"

    STEP="handing the settings to the VM"
    # Moved into place at the end, so the install never starts with half of them
    setup_env | qm guest exec "$CTID" --pass-stdin 1 -- sh -c \
        'umask 077; cat >/root/.wt-setup.part && mv /root/.wt-setup.part /root/wt-setup.env' 2>>"$LOG" |
        python3 -c 'import json,sys; sys.exit(json.load(sys.stdin).get("exitcode", 1))'

    STEP="installing WireTrack inside the VM"
    msg_info "Installing WireTrack (a few minutes)"
    local status=""
    for i in $(seq 1 240); do
        status="$(qm guest exec "$CTID" -- cat /root/wt-install.status 2>/dev/null |
            python3 -c 'import json,sys; print(json.load(sys.stdin).get("out-data","").strip())' 2>/dev/null || true)"
        [[ -n $status ]] && break
        sleep 5
    done
    rm -f "$SNIPPET"
    run qm set "$CTID" --delete cicustom
    if [[ $status != 0 ]]; then
        msg_error "The install inside the VM failed. Log: qm guest exec $CTID -- tail -n 40 /var/log/wiretrack-firstboot.log"
        false
    fi
    msg_ok "Installed WireTrack"
    IP="$(qm guest cmd "$CTID" network-get-interfaces | python3 -c '
import json, sys
for nic in json.load(sys.stdin):
    if nic.get("name") == "lo":
        continue
    for a in nic.get("ip-addresses", []):
        if a.get("ip-address-type") == "ipv4":
            print(a["ip-address"]); sys.exit()')"
    notes qm
}

main() {
    header
    preflight
    defaults

    local mode="${MODE:-}"
    while :; do
        if [[ -z $mode ]]; then
            mode="$(whiptail --backtitle "$BACKTITLE" --title "WireTrack" --menu \
                "Create a WireTrack server.\n\nDefault settings: an LXC with $CORES cores, $RAM MB RAM, ${DISK} GB disk, DHCP on $BRG." \
                15 70 3 default "Default settings" advanced "Advanced settings (static IP, VLAN, storage…)" exit "Exit" \
                3>&1 1>&2 2>&3)" || exit 0
        fi
        case "$mode" in
            exit) exit 0 ;;
            advanced) advanced || { mode=""; continue; } ;;
            default)
                preset CTID || ! id_taken "$CTID" || CTID="$(pvesh get /cluster/nextid)" ;;
            *) msg_error "MODE must be default or advanced"; exit 1 ;;
        esac
        app_questions || { mode=""; continue; }
        # Scripted runs (MODE set) skip the confirmation
        if [[ -n ${MODE:-} ]] || whiptail --backtitle "$BACKTITLE" --title "Create this server?" \
            --yes-button "Create" --no-button "Go back" --yesno "$(summary)" 30 80; then
            break
        fi
        mode=""
    done

    header
    echo -e "${BOLD}Creating WireTrack${CL}\n"
    summary | sed 's/^/   /'
    echo
    if [[ $TYPE == vm ]]; then
        create_vm
    else
        pick_template
        create_container
        configure_access
        install_app
    fi
    trap - ERR

    echo
    echo -e " ${CM} ${GN}Done!${CL} WireTrack is running in $([[ $TYPE == vm ]] && echo VM || echo container) ${BL}$CTID${CL} at ${BL}http://$IP:$PORT${CL}."
    if [[ -n $BASE_URL ]]; then
        echo -e "   Point your reverse proxy at ${BL}http://$IP:$PORT${CL} for ${BL}$BASE_URL${CL}."
    else
        echo -e "   Set the public address (your reverse proxy) later with ${BL}wiretrack-setup${CL}."
    fi
    echo -e "   Then install the WireTrack app, enter the address and sign in as ${BL}$ADMIN_USER${CL}."
    echo -e "   ${DGN}Console tools inside: wiretrack-setup, wiretrack-update, wiretrack-backup${CL}"
    rm -f "$LOG"
}

main "$@"
