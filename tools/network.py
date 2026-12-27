#!/usr/bin/env python3
"""Sets up this app for a Haveno network. See OPERATORS.md.

network.py set RELEASE [--name NAME] [--id APP_ID] [--link URL] [--stagenet] [--data-name NAME] [--other-version] [--file FILE]
    RELEASE is the GitHub release (…/releases/tag/…) or a folder on a web server with daemon-linux-x86_64.jar and daemon-linux-aarch64.jar.
    Everything else about the network, like the trading fees, is read out of the daemon. Run it again with a newer release to update.
network.py show [--file FILE]       what the app is set up for
network.py key                      makes the key that signs your releases (once; keep a backup)
"""
import argparse, hashlib, io, json, os, re, secrets, shutil, subprocess, sys, tempfile, urllib.error, urllib.request, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JARS = {"x86_64": "daemon-linux-x86_64.jar", "arm64-v8a": "daemon-linux-aarch64.jar"}
HEAD = """# The Haveno network this app is for. Written by tools/network.py, see OPERATORS.md.
"""


def read(path):
    if not os.path.exists(path):
        return {}
    return dict(line.strip().split("=", 1) for line in open(path) if "=" in line and not line.startswith("#"))


def get(url, **headers):
    return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "network.py", **headers}), timeout=60)


def tool(name):
    home = os.environ.get("JAVA_HOME")
    found = shutil.which(name, path=home + "/bin") if home else shutil.which(name)
    return found or sys.exit(f"{name} not found; set JAVA_HOME to a JDK")


class Remote(io.RawIOBase):
    """A file on a web server, of which only the parts that are needed get loaded."""

    def __init__(self, url, size):
        self.url, self.size, self.at = url, size, 0

    def seekable(self): return True
    def readable(self): return True
    def tell(self): return self.at

    def seek(self, offset, whence=0):
        self.at = offset + (0, self.at, self.size)[whence]
        return self.at

    def readinto(self, buffer):
        if self.at >= self.size:
            return 0
        end = min(self.at + len(buffer), self.size)
        with get(self.url, Range=f"bytes={self.at}-{end - 1}") as r:
            if r.status != 206:
                raise OSError("the server cannot send parts of a file")
            data = r.read()
        buffer[:len(data)] = data
        self.at += len(data)
        return len(data)


def download(url):
    """Size and checksum by loading all of it. The file is kept open for reading and vanishes with the program."""
    print("loading", url)
    out, digest = tempfile.TemporaryFile(), hashlib.sha256()
    with get(url) as r:
        while part := r.read(1 << 20):
            digest.update(part)
            out.write(part)
    return out, out.tell(), digest.hexdigest()


def find(release):
    """For each processor: address, size, checksum and the opened file, if it had to be loaded."""
    m = re.fullmatch(r"https://github\.com/([^/]+/[^/]+)/releases/(?:tag/([^/?#]+)|latest)/?", release)
    if not m:
        found = {}
        for abi, jar in JARS.items():
            url = release.rstrip("/") + "/" + jar
            file, size, sha = download(url)
            found[abi] = (url, size, sha, file)
        return found
    with get(f"https://api.github.com/repos/{m[1]}/releases/" + (f"tags/{m[2]}" if m[2] else "latest")) as r:
        assets = {a["name"]: a for a in json.load(r)["assets"]}
    found = {}
    for abi, jar in JARS.items():
        if jar not in assets:
            sys.exit(f"The release has no {jar}. Its daemon has to be published for both processors: {', '.join(JARS.values())}")
        a = assets[jar]
        kind, _, sha = (a.get("digest") or "").partition(":")
        if kind == "sha256":
            found[abi] = (a["browser_download_url"], a["size"], sha, None)
        else:  # releases from before GitHub kept checksums
            file, size, sha = download(a["browser_download_url"])
            found[abi] = (a["browser_download_url"], size, sha, file)
    return found


def constants(jar, *classes):
    """The constants of some classes. The daemon is only read, not run."""
    out = {}
    with zipfile.ZipFile(jar) as z, tempfile.TemporaryDirectory() as tmp:
        for name in classes:
            path = f"{tmp}/{name.split('/')[-1]}.class"
            with open(path, "wb") as f:
                f.write(z.read(name + ".class"))
            text = subprocess.run([tool("javap"), "-constants", "-p", path], check=True, capture_output=True, text=True).stdout
            for key, value in re.findall(r"static final \S+ (\w+) = (.+);", text):
                out[key] = value.strip('"') if value.startswith('"') else value.rstrip("dfL")
    return out


def short(number):
    return f"{float(number):.6f}".rstrip("0").rstrip(".")


def show(p):
    def fees(key):
        maker, taker, both = (f"{float(x) * 100:g} %" for x in p[key].split())
        return f"maker {maker}, taker {taker}, maker if the buyer needs no deposit {both}"
    print(f"""{p['app.name']} ({p['app.id']}), build {p['app.build']}
network   {p['network']}, Haveno {p['daemon.version']}, data folder {p['haveno.appName']}
fees      {fees('fee.traditional')}
  crypto  {fees('fee.crypto')}
daemon    {p['daemon.arm64-v8a.url']}""")


def set_up(a):
    old = read(a.file)
    app_id, name = a.id or old.get("app.id"), a.name or old.get("app.name")
    if not app_id or not name:
        sys.exit("--name and --id are needed the first time")
    if not re.fullmatch(r"[a-zA-Z]\w*(\.[a-zA-Z]\w*)+", app_id):
        sys.exit(f"{app_id} is not a valid app id; use something like org.example.haveno")
    same = app_id == old.get("app.id")
    if not same and (not a.id or not a.name):
        sys.exit("a new app needs both --name and --id")
    supported = read(ROOT + "/runtime.properties")["daemon.supported"]
    try:
        found = find(a.release)
        url, size, _, file = found["x86_64"]
        c = constants(file or io.BufferedReader(Remote(url, size), 1 << 18), "haveno/core/trade/HavenoUtils", "haveno/common/app/Version", "haveno/core/app/HavenoExecutable")
    except urllib.error.HTTPError as e:
        sys.exit(f"Not found: {e.url}. Copy the address of the release page from the browser." if e.code == 404 else f"Could not read the daemon: {e}")
    except (urllib.error.URLError, zipfile.BadZipFile, OSError) as e:
        sys.exit(f"Could not read the daemon: {e}")
    try:
        version = c["VERSION"]
        fees = {kind: " ".join(short(c[key]) for key in (f"MAKER_FEE_PCT_{kind}", f"TAKER_FEE_PCT_{kind}", f"MAKER_FEE_FOR_TAKER_WITHOUT_DEPOSIT_PCT_{kind}"))
                for kind in ("TRADITIONAL", "CRYPTO")}
        data_name = a.data_name or (old["haveno.appName"] if same else c["DEFAULT_APP_NAME"])
    except KeyError as e:
        sys.exit(f"This daemon has no {e}; its version is probably too different from {supported}")
    if version != supported and not a.other_version:
        sys.exit(f"This daemon is version {version}, the app is made for {supported}. Taking part with another version can break trades. "
                 "Update the app first, or add --other-version to try it.")
    if same and data_name != old["haveno.appName"]:
        sys.exit("Another data folder would hide the wallets of everyone who uses the app. Only a new app (--id) can have one.")
    network = "XMR_STAGENET" if a.stagenet else "XMR_MAINNET"
    if same and network != old["network"]:
        sys.exit(f"This app is for {old['network']}." + (" Add --stagenet." if old["network"] == "XMR_STAGENET" else " A test network needs an own --id."))
    changed = any(old.get(f"daemon.{abi}.sha256") != f[2] for abi, f in found.items())
    p = {
        "app.id": app_id, "app.name": name, "app.link": a.link or (old.get("app.link") if same else None) or re.sub(r"/releases/.*", "", a.release),
        "app.build": str(int(old.get("app.build", 1)) + (1 if changed else 0)) if same else "1",
        "network": network, "haveno.appName": data_name, "fee.traditional": fees["TRADITIONAL"], "fee.crypto": fees["CRYPTO"], "daemon.version": version,
    }
    for abi, (url, size, sha, _) in found.items():
        p |= {f"daemon.{abi}.url": url, f"daemon.{abi}.bytes": str(size), f"daemon.{abi}.sha256": sha}
    notes = {
        "app.build": "Android only installs an update with a higher number",
        "haveno.appName": "folder of the daemon's data, also inside a backup; never change it for an app that people use",
        "fee.traditional": "share of the amount: maker, taker, maker if the buyer needs no deposit. Must be what the daemon charges",
        "daemon.version": "downloads are only used if their SHA-256 matches",
    }
    with open(a.file, "w") as f:
        f.write(HEAD + "".join(("\n# " + notes[k] + "\n" if k in notes else "") + f"{k}={v}\n" for k, v in p.items()))
    show(p)


def key():
    store, props = ROOT + "/release.keystore", ROOT + "/signing.properties"
    if os.path.exists(store) or os.path.exists(props):
        sys.exit("There is a key already. Updates must be signed with the same one, so it is left alone.")
    password = secrets.token_urlsafe(24)
    subprocess.run([tool("keytool"), "-genkeypair", "-keystore", store, "-alias", "app", "-keyalg", "RSA", "-keysize", "4096", "-validity", "10000",
                    "-dname", "CN=Haveno app", "-storepass:env", "KEY_PASSWORD"], check=True, env={**os.environ, "KEY_PASSWORD": password}, stderr=subprocess.DEVNULL)
    os.chmod(store, 0o600)
    with open(os.open(props, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "w") as f:
        f.write(f"file=release.keystore\nalias=app\npassword={password}\n")
    print("Made release.keystore and signing.properties. Back up both now and keep them secret:\n"
          "without them you can never update the app for people who have it, and whoever has them can publish fake updates.")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="what", required=True)
    s = sub.add_parser("set")
    s.add_argument("release")
    for option in ("--name", "--id", "--link", "--data-name"):
        s.add_argument(option)
    s.add_argument("--stagenet", action="store_true")
    s.add_argument("--other-version", action="store_true")
    for x in (s, sub.add_parser("show")):
        x.add_argument("--file", default=ROOT + "/network.properties")
    sub.add_parser("key")
    a = parser.parse_args()
    if a.what == "set":
        set_up(a)
    elif a.what == "show":
        show(read(a.file))
    else:
        key()


main()
