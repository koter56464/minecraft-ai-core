"""Archive reproducible evidence, excluding test game saves, caches, and launcher files."""
import argparse
import hashlib
from pathlib import Path
import zipfile

EXCLUDE = {"Verification.zip", "Verification.partial", "stage-a"}
WORKER_ARTIFACTS = {"client.log", "summary.json", "summary.md"}
FLIGHT_ARTIFACTS = {"manifest.json", "incidents.json", "tail.jsonl"}

def include(relative):
    if relative.name in EXCLUDE or any(part in {"saves", "libraries", "config", "cache", "__pycache__", "tmp"} for part in relative.parts):
        return False
    if len(relative.parts) == 1:
        return relative.suffix in {".md", ".csv", ".log", ".json", ".txt", ".zip", ".patch"}
    if relative.parts[0] == "junit" and relative.name.startswith("TEST-") and relative.suffix == ".xml":
        return True
    if relative.name in WORKER_ARTIFACTS:
        return True
    if "mcaicore-flight" in relative.parts:
        return relative.name in FLIGHT_ARTIFACTS or relative.name.endswith(".jsonl.gz") or relative.suffix == ".partial"
    return False

def verify_archive(output, tools):
    tmp = output / "Verification.partial"
    manifest = {}
    files = [(f, str(f.relative_to(output).as_posix()))
             for f in output.rglob("*") if f.is_file() and include(f.relative_to(output))]
    tools_root = Path(__file__).resolve().parents[1]
    files += [(tool, "tools/" + tool.resolve().relative_to(tools_root).as_posix()) for tool in tools]
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=5) as z:
        for path, name in sorted(files, key=lambda e:e[1]):
            digest = hashlib.sha256()
            with path.open("rb") as source, z.open(name, "w") as target:
                while data := source.read(1024 * 1024):
                    target.write(data)
                    digest.update(data)
            manifest[name] = digest.hexdigest()
        z.writestr("SHA256SUMS.txt", "".join(f"{h}  {name}\n" for name,h in manifest.items()))
    with zipfile.ZipFile(tmp) as z:
        for name, digest in manifest.items():
            with z.open(name) as stream:
                assert hashlib.file_digest(stream,"sha256").hexdigest() == digest, name
    tmp.replace(output / "Verification.zip")
    print(f"Verified {len(manifest)} entries.")

if __name__ == "__main__":
    arg = argparse.ArgumentParser()
    arg.add_argument("output", type=Path)
    arg.add_argument("tools", nargs="*",type=Path)
    opts=arg.parse_args()
    verify_archive(opts.output, opts.tools)
