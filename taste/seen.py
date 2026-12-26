"""Writes taste/seen.txt, the titles Home keeps off its shelves; install.sh pushes it to the TV.

    python taste/seen.py

Every kept title in taste/resolved.tsv (the imported history) and taste/overrides.tsv, one
"movie:155<tab>The Dark Knight" per line. Gitignored, like the history it comes from.
"""
import os
import re

HERE = os.path.dirname(os.path.abspath(__file__))
ID = re.compile(r"(tv|movie):\d+$")


def main():
    seen = {}
    for name, column in (("resolved.tsv", 3), ("overrides.tsv", 1)):
        path = os.path.join(HERE, name)
        if not os.path.exists(path):
            continue
        for line in open(path, encoding="utf-8"):
            cols = line.rstrip("\r\n").split("\t")
            if not line.startswith("#") and len(cols) > column and ID.match(cols[column].strip()):
                seen.setdefault(cols[column].strip(), cols[0])
    with open(os.path.join(HERE, "seen.txt"), "w", encoding="utf-8", newline="\n") as out:
        out.writelines(f"{k}\t{t}\n" for k, t in seen.items())
    print(len(seen), "titles in taste/seen.txt")


if __name__ == "__main__":
    main()
