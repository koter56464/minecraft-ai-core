"""Bundle redacted incident exports into a self-contained offline viewer."""
import base64
import gzip
import json
from pathlib import Path
import sys


def build(dest, files):
    samples={}
    for file in files:
        raw=file.read_bytes()
        header=json.loads(raw.splitlines()[0])
        if header.get("exportVersion") != 1:
            raise ValueError("use only redacted incident JSONL exports")
        samples[file.stem]=base64.b64encode(gzip.compress(raw,mtime=0)).decode("ascii")
    template=Path(__file__).with_name("viewer.html").read_text(encoding="utf8")
    bundle=json.dumps(samples).replace("<",r"\u003c")
    with dest.open("x",encoding="utf8") as out:
        out.write(template.replace("/*EXAMPLES*/{}",bundle))


if __name__=="__main__":
    build(Path(sys.argv[1]),[Path(file) for file in sys.argv[2:]])
