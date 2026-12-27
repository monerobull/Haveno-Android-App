#!/usr/bin/env python3
"""Sets up the Haveno networks this app offers. See OPERATORS.md.

network.py set ID RELEASE [--name NAME] [--stagenet] [--data-name NAME] [--other-version]
    Adds the network ID to the app, or gives it a newer daemon. ID is a short name of your choice that never changes, like retoswap.
    RELEASE is the GitHub release (…/releases/tag/…) or a folder on a web server with daemon-linux-x86_64.jar and daemon-linux-aarch64.jar.
    Everything else about the network, like the trading fees, is read out of the daemon.
network.py show                     which networks the app offers
network.py key                      makes the key that signs your releases (once; keep a backup)
"""
import argparse, hashlib, http.client, io, json, os, re, secrets, shutil, subprocess, sys, tempfile, urllib.error, urllib.request, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JARS = {"x86_64": "daemon-linux-x86_64.jar", "arm64-v8a": "daemon-linux-aarch64.jar"}
APP = ROOT + "/app.properties"
HEAD = """# Written by tools/network.py, see OPERATORS.md.
"""


def read(path):
    if not os.path.exists(path):
        return {}
    return dict(line.strip().split("=", 1) for line in open(path) if "=" in line and not line.startswith("#"))


def get(url, **headers):
    for attempt in range(4):
        try:
            return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "network.py", **headers}), timeout=15)
        except urllib.error.HTTPError:
            raise
        except OSError:
            if attempt == 3:
                raise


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
        for attempt in range(3):  # one lost part should not mean starting over
            try:
                with get(self.url, Range=f"bytes={self.at}-{end - 1}") as r:
                    if r.status != 206:
                        sys.exit("The server cannot send parts of a file")
                    data = r.read()
                self.url = r.url  # GitHub sends every request on to another server; the next one goes there directly
                break
            except (OSError, http.client.HTTPException) as e:
                if attempt == 2:
                    sys.exit(f"Could not read the daemon, the connection broke: {e}")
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


def signed_at(network, found):
    """Checks the signed list of checksums that comes with the release against networks/ID.asc. Returns when it was signed, or None if the network has no key."""
    public = f"{ROOT}/networks/{network}.asc"
    if not os.path.exists(public):
        return None
    m = re.match(r"(https://github\.com/[^/]+/[^/]+/releases/download/[^/]+)/", found["x86_64"][0])
    if not m:
        sys.exit("The network has a key, but signatures can only be checked for releases on GitHub.")
    project, tag = re.match(r"https://github\.com/([^/]+/[^/]+)/releases/download/([^/]+)", m[1]).groups()
    with get(f"https://api.github.com/repos/{project}/releases/tags/{tag}") as r:
        names = [a["name"] for a in json.load(r)["assets"]]
    lists = [n for n in names if n.endswith(".hashes.sig") and n[:-4] in names]
    if len(lists) != 1:
        sys.exit("The release is not signed: it needs one file ending in .hashes and its signature ending in .hashes.sig")
    with tempfile.TemporaryDirectory() as d:
        for name, url in (("list.sig", lists[0]), ("list", lists[0][:-4])):
            with get(f"{m[1]}/{url}") as r, open(f"{d}/{name}", "wb") as f:
                f.write(r.read())
        subprocess.run(["gpg", "--batch", "--yes", "-q", "--dearmor", "-o", f"{d}/key.gpg", public], check=True)
        check = subprocess.run(["gpgv", "--status-fd", "1", "--keyring", f"{d}/key.gpg", f"{d}/list.sig", f"{d}/list"], capture_output=True, text=True)
        valid = re.search(r"^\[GNUPG:\] VALIDSIG \S+ \S+ (\d+)", check.stdout, re.M)
        if check.returncode or not valid:
            sys.exit("The signature of the release is wrong:\n" + check.stderr)
        lines = [line.strip() for line in open(f"{d}/list") if line.strip()]
    for abi, jar in JARS.items():
        if [lines[i + 1] for i, line in enumerate(lines[:-1]) if line == jar] != ["sha256:" + found[abi][2]]:
            sys.exit(f"The signed list has another checksum for {jar}, or none.")
    return valid[1]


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


def path(network):
    return f"{ROOT}/networks/{network}.properties"


def show(network):
    p = read(path(network))
    if not p:
        return print(f"{network}: networks/{network}.properties is missing")
    def fees(key):
        maker, taker, both = (f"{float(x) * 100:g} %" for x in p[key].split())
        return f"maker {maker}, taker {taker}, maker if the buyer needs no deposit {both}"
    print(f"""{p['name']} ({network})
network   {p['network']}, Haveno {p['daemon.version']}, data folder {p['haveno.appName']}
fees      {fees('fee.traditional')}
  crypto  {fees('fee.crypto')}
daemon    {p['daemon.arm64-v8a.url']}
""")


def in_app(network, changed):
    """Puts the network on the app's list, and raises the build number so that phones accept the update."""
    text, p = open(APP).read(), read(APP)
    listed = p["app.networks"].split()
    if network not in listed:
        text = text.replace("app.networks=" + p["app.networks"], "app.networks=" + " ".join(listed + [network]))
    if network not in listed or changed:
        text = text.replace("app.build=" + p["app.build"], f"app.build={int(p['app.build']) + 1}")
    with open(APP, "w") as f:
        f.write(text)


def set_up(a):
    if not re.fullmatch(r"[a-z0-9-]+", a.id) or a.id.startswith("custom-"):
        sys.exit("The id may only have small letters, digits and -, and not start with custom-")
    old = read(path(a.id))
    name = a.name or old.get("name")
    if not name:
        sys.exit("--name is needed the first time")
    supported = read(ROOT + "/runtime.properties")["daemon.supported"]
    try:
        found = find(a.release)
        url, size, _, file = found["x86_64"]
        c = constants(file or io.BufferedReader(Remote(url, size), 1 << 20), "haveno/core/trade/HavenoUtils", "haveno/common/app/Version", "haveno/core/app/HavenoExecutable")
        signed = signed_at(a.id, found)
    except urllib.error.HTTPError as e:
        sys.exit(f"Not found: {e.url}. Copy the address of the release page from the browser." if e.code == 404 else f"Could not read the daemon: {e}")
    except (urllib.error.URLError, zipfile.BadZipFile, OSError) as e:
        sys.exit(f"Could not read the daemon: {e}")
    try:
        version = c["VERSION"]
        fees = {kind: " ".join(short(c[key]) for key in (f"MAKER_FEE_PCT_{kind}", f"TAKER_FEE_PCT_{kind}", f"MAKER_FEE_FOR_TAKER_WITHOUT_DEPOSIT_PCT_{kind}"))
                for kind in ("TRADITIONAL", "CRYPTO")}
        data_name = a.data_name or old.get("haveno.appName") or c["DEFAULT_APP_NAME"]
    except KeyError as e:
        sys.exit(f"This daemon has no {e}; its version is probably too different from {supported}")
    if version != supported and not a.other_version:
        sys.exit(f"This daemon is version {version}, the app is made for {supported}. Taking part with another version can break trades. "
                 "Update the app first, or add --other-version to try it.")
    if old and data_name != old["haveno.appName"]:
        sys.exit("Another data folder would hide the wallets of everyone who uses this network. Only a new network can have one.")
    network = "XMR_STAGENET" if a.stagenet else "XMR_MAINNET"
    if old and network != old["network"]:
        sys.exit(f"{a.id} is for {old['network']}." + (" Add --stagenet." if old["network"] == "XMR_STAGENET" else " A test network needs an id of its own."))
    changed = any(old.get(f"daemon.{abi}.sha256") != f[2] for abi, f in found.items())
    if signed and int(signed) < int(old.get("daemon.signed", 0)):
        sys.exit("This release was signed before the one the app has. Phones would not accept it.")
    p = {"name": name, "network": network, "haveno.appName": data_name, "haveno.ownName": c["DEFAULT_APP_NAME"], "fee.traditional": fees["TRADITIONAL"], "fee.crypto": fees["CRYPTO"], "daemon.version": version}
    # networks do not always raise the version inside for a small fix; the app compares releases by this number
    number = re.search(r"\d+(\.\d+){1,3}", found["x86_64"][0].split("/")[-2])
    p["daemon.release"] = number[0] if number else version
    if signed:
        p["daemon.signed"] = signed
    for abi, (url, size, sha, _) in found.items():
        p |= {f"daemon.{abi}.url": url, f"daemon.{abi}.bytes": str(size), f"daemon.{abi}.sha256": sha}
    notes = {
        "haveno.appName": "folder of the daemon's data, also inside a backup; never change it for a network that people use",
        "fee.traditional": "share of the amount: maker, taker, maker if the buyer needs no deposit. Must be what the daemon charges",
        "haveno.ownName": "what the daemon calls itself",
        "daemon.signed": "when the network signed this daemon; the app does not accept one that was signed earlier",
        "daemon.version": "downloads are only used if their SHA-256 matches",
    }
    with open(path(a.id), "w") as f:
        f.write(HEAD + "".join(("\n# " + notes[k] + "\n" if k in notes else "") + f"{k}={v}\n" for k, v in p.items()))
    in_app(a.id, changed)
    show(a.id)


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
    s.add_argument("id")
    s.add_argument("release")
    for option in ("--name", "--data-name"):
        s.add_argument(option)
    s.add_argument("--stagenet", action="store_true")
    s.add_argument("--other-version", action="store_true")
    sub.add_parser("show")
    sub.add_parser("key")
    a = parser.parse_args()
    if a.what == "set":
        set_up(a)
    elif a.what == "show":
        for network in read(APP)["app.networks"].split():
            show(network)
    else:
        key()


main()
