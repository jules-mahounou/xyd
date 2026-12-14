#!/usr/bin/env python3
"""
Déploiement FTP sur TOUS les serveurs actifs (page « Serveurs » de l'admin), plus le serveur historique
des secrets GitHub (FTP_HOST…) s'il n'est pas déjà dans la liste.

  python3 ftp_deploy.py [--check chemin] local:distant [local:distant …]

- Les fichiers .json peuvent contenir {{BASE}} : remplacé par l'adresse publique de chaque serveur
  (ex. apk_url propre à chaque domaine), pour que chaque miroir soit autonome.
- Les fichiers sont envoyés dans l'ordre donné (APK avant le .json de version).
- --check : après l'envoi, vérifie que <adresse publique>/<chemin> répond (200).
- Échec d'un serveur : signalé, les autres continuent. Échec de tous : code de sortie 1.

Variables : SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY (liste des serveurs), FTP_HOST, FTP_USER, FTP_PASSWORD,
            FTP_DIR, FTP_PUBLIC_URL (serveur historique, défaut https://xydhub.tech).
"""
import ftplib, io, json, os, posixpath, sys, time, urllib.request


def rest(path, body=None, method="POST"):
    url, key = os.environ.get("SUPABASE_URL", "").rstrip("/"), os.environ.get("SUPABASE_SERVICE_ROLE_KEY", "")
    if not url or not key:
        return None
    req = urllib.request.Request(f"{url}/rest/v1/{path}", method=method, data=None if method == "GET" else json.dumps(body or {}).encode())
    req.add_header("apikey", key)
    if key.startswith("eyJ"):
        req.add_header("Authorization", f"Bearer {key}")
    req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, timeout=30) as r:
        raw = r.read()
    return json.loads(raw) if raw else None


def servers():
    out = []
    try:
        out = rest("rpc/deploy_servers_credentials") or []
    except Exception as e:
        print(f"::warning::Liste des serveurs illisible ({e}) : serveur des secrets GitHub seulement.")
    host = os.environ.get("FTP_HOST", "")
    try:  # désactivé dans l'admin (même hôte FTP ou même domaine public) → on ne déploie plus dessus
        allrows = rest("deploy_servers?select=host,public_url,active", method="GET") or []
        pub = os.environ.get("FTP_PUBLIC_URL", "https://xydhub.tech").split("://")[-1].strip("/")
        if any(not r["active"] and (r["host"].lower() == host.lower() or (r["public_url"] or "").split("://")[-1].strip("/") == pub) for r in allrows):
            print("Serveur des secrets GitHub désactivé dans l'admin : ignoré.")
            host = ""
    except Exception:
        pass
    if host and not any(s["host"].lower() == host.lower() for s in out):
        out.insert(0, {"id": None, "name": "xydhub.tech (secrets GitHub)", "host": host, "port": 21,
                       "username": os.environ.get("FTP_USER", ""), "password": os.environ.get("FTP_PASSWORD", ""),
                       "remote_dir": os.environ.get("FTP_DIR", ""), "protocol": "ftp",
                       "public_url": os.environ.get("FTP_PUBLIC_URL", "https://xydhub.tech")})
    return [s for s in out if s.get("password")]


def connect(s):
    cls = ftplib.FTP_TLS if s.get("protocol") == "ftps" else ftplib.FTP
    f = cls()
    f.connect(s["host"], int(s.get("port") or 21), timeout=60)
    f.login(s["username"], s["password"])
    if isinstance(f, ftplib.FTP_TLS):
        f.prot_p()
    f.set_pasv(True)
    d = (s.get("remote_dir") or "").strip().strip("/")
    if d and d != ".":
        f.cwd(d)
    return f


def mkdirs(f, path):
    d = posixpath.dirname(path)
    if not d:
        return
    here = f.pwd()
    for part in d.split("/"):
        try:
            f.cwd(part)
        except ftplib.error_perm:
            f.mkd(part)
            f.cwd(part)
    f.cwd(here)


def deploy(s, pairs, check):
    base = s["public_url"].rstrip("/")
    for attempt in range(3):
        try:
            f = connect(s)
            for local, remote in pairs:
                data = open(local, "rb").read()
                if local.endswith(".json"):
                    data = data.replace(b"{{BASE}}", base.encode())
                mkdirs(f, remote)
                f.storbinary(f"STOR {remote}", io.BytesIO(data))
                print(f"  ↑ {remote} ({len(data) // 1024} Ko)")
            f.quit()
            break
        except Exception as e:
            if attempt == 2:
                raise
            print(f"  ! {e} — nouvel essai")
            time.sleep(5 * (attempt + 1))
    if check:
        req = urllib.request.Request(f"{base}/{check}?t={int(time.time())}", method="GET", headers={"Cache-Control": "no-cache"})
        with urllib.request.urlopen(req, timeout=30) as r:
            if r.status != 200:
                raise RuntimeError(f"{base}/{check} répond {r.status}")
        print(f"  ✓ {base}/{check} répond")


def listing():
    """Diagnostic : contenu du dossier d'arrivée (et d'un niveau en dessous) de chaque serveur."""
    for s in servers():
        print(f"▶ {s['name']} ({s['public_url']})")
        try:
            f = connect(s)
            print(f"  dossier d'arrivée : {f.pwd()}")
            for name in sorted(f.nlst()):
                if name in (".", ".."):
                    continue
                sub = ""
                try:
                    here = f.pwd(); f.cwd(name)
                    sub = "/  → " + ", ".join(sorted(n for n in f.nlst() if n not in (".", ".."))[:12])
                    f.cwd(here)
                except Exception:
                    pass
                print(f"  {name}{sub}")
            f.quit()
        except Exception as e:
            print(f"  échec : {e}")
    return 0


def main():
    args = sys.argv[1:]
    if args[:1] == ["--list"]:
        return listing()
    check = None
    if args[:1] == ["--check"]:
        check, args = args[1], args[2:]
    pairs = [a.split(":", 1) for a in args]
    pairs = [(l, r) for l, r in pairs if os.path.isfile(l)]
    if not pairs:
        print("Rien à envoyer.")
        return 0
    targets = servers()
    if not targets:
        print("::warning::Aucun serveur FTP configuré : rien n'a été mis en ligne.")
        return 0
    ok = 0
    for s in targets:
        print(f"▶ {s['name']} ({s['public_url']})")
        try:
            deploy(s, pairs, check)
            ok += 1
            status = f"ok · {len(pairs)} fichier(s)"
        except Exception as e:
            print(f"::warning::{s['name']} : échec du déploiement — {e}")
            status = f"échec : {e}"
        if s.get("id"):
            try:
                rest("rpc/deploy_server_report", {"p_id": s["id"], "p_status": status})
            except Exception:
                pass
    print(f"\n{ok}/{len(targets)} serveur(s) à jour.")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
