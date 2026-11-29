"""A tiny OpenID Connect provider for tests, served through httpx.MockTransport."""

import json
import secrets
import time
from urllib.parse import parse_qs, urlsplit

import httpx
import jwt
from cryptography.hazmat.primitives.asymmetric import rsa
from jwt.algorithms import RSAAlgorithm

from wiretrack import security


class FakeIdP:
    def __init__(self, issuer="https://idp.example.com", client_id="wiretrack", client_secret="s3cret"):
        self.issuer, self.client_id, self.client_secret = issuer, client_id, client_secret
        self.key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        self.kid = "k1"
        self.codes: dict[str, dict] = {}
        self.refresh_tokens: dict[str, dict] = {}
        self.userinfo_extra: dict = {}
        self.tamper: dict = {}  # change ID token fields to test validation

    def jwk(self):
        jwk = json.loads(RSAAlgorithm.to_jwk(self.key.public_key()))
        return {**jwk, "kid": self.kid, "use": "sig", "alg": "RS256"}

    def id_token(self, claims: dict, nonce: str | None) -> str:
        t = int(time.time())
        body = {"iss": self.issuer, "aud": self.client_id, "iat": t, "exp": t + 300, **claims}
        if nonce:
            body["nonce"] = nonce
        body.update(self.tamper.get("claims", {}))
        key = self.tamper.get("key", self.key)
        return jwt.encode(body, key, algorithm="RS256", headers={"kid": self.kid})

    def authorize(self, authorize_url: str, claims: dict) -> tuple[str, str]:
        """Plays the person signing in: returns (code, state) as the IdP would redirect them back."""
        q = {k: v[0] for k, v in parse_qs(urlsplit(authorize_url).query).items()}
        assert q["client_id"] == self.client_id and q["code_challenge_method"] == "S256"
        code = secrets.token_urlsafe(16)
        self.codes[code] = {"claims": claims, "nonce": q["nonce"], "challenge": q["code_challenge"],
                            "redirect_uri": q["redirect_uri"]}
        return code, q["state"]

    def handler(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if path == "/.well-known/openid-configuration":
            base = self.issuer
            return httpx.Response(200, json={
                "issuer": self.issuer, "authorization_endpoint": base + "/authorize",
                "token_endpoint": base + "/token", "jwks_uri": base + "/jwks",
                "userinfo_endpoint": base + "/userinfo", "code_challenge_methods_supported": ["S256"],
                "scopes_supported": ["openid", "profile", "email", "offline_access"],
                "token_endpoint_auth_methods_supported": ["client_secret_basic"],
            })
        if path == "/jwks":
            return httpx.Response(200, json={"keys": [self.jwk()]})
        if path == "/userinfo":
            token = request.headers.get("authorization", "")[7:]
            grant = self.refresh_tokens.get(token) or {}
            return httpx.Response(200, json={**grant.get("claims", {}), **self.userinfo_extra})
        if path == "/token":
            auth = request.headers.get("authorization", "")
            if auth != httpx.BasicAuth(self.client_id, self.client_secret)._auth_header:
                return httpx.Response(401, json={"error": "invalid_client"})
            form = {k: v[0] for k, v in parse_qs(request.content.decode()).items()}
            if form["grant_type"] == "authorization_code":
                grant = self.codes.pop(form["code"], None)
                if grant is None or security.pkce_challenge(form["code_verifier"]) != grant["challenge"]:
                    return httpx.Response(400, json={"error": "invalid_grant"})
                nonce = grant["nonce"]
            elif form["grant_type"] == "refresh_token":
                grant = self.refresh_tokens.pop(form["refresh_token"], None)
                if grant is None:
                    return httpx.Response(400, json={"error": "invalid_grant"})
                nonce = None
            else:
                return httpx.Response(400, json={"error": "unsupported_grant_type"})
            refresh = secrets.token_urlsafe(16)
            access = secrets.token_urlsafe(16)
            self.refresh_tokens[refresh] = {"claims": grant["claims"]}
            self.refresh_tokens[access] = {"claims": grant["claims"]}
            return httpx.Response(200, json={"access_token": access, "token_type": "Bearer",
                                             "id_token": self.id_token(grant["claims"], nonce),
                                             "refresh_token": refresh})
        return httpx.Response(404)

    def set_claims_for_refresh(self, claims: dict) -> None:
        """What the IdP says about the person on their next refresh (e.g. a group removed)."""
        for grant in self.refresh_tokens.values():
            grant["claims"] = claims

    def revoke_all(self) -> None:
        self.refresh_tokens.clear()
