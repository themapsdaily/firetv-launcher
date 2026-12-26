"""Writes taste/goodwatch-import.zip: the ratings and watched films, ready for GoodWatch.

    python taste/goodwatch.py

Upload it at goodwatch.app/settings/imports under Trakt. It uses Trakt's export layout because
GoodWatch's own CSV import takes films only. GoodWatch scores are whole numbers, so half points
round up (8.5 becomes 9), as its TMDB import does; taste/ratings.csv keeps the originals.
"""
import csv
import json
import math
import os
import re
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
TASTE = os.path.join(HERE, "..", "home", "app", "src", "main", "java", "com", "siddh", "home", "Taste.java")
OUT = os.path.join(HERE, "goodwatch-import.zip")


def path(name):
    return os.path.join(HERE, name)


def main():
    titles, ids = {}, {}   # "movie:155" -> [title, year, last watched]; history title -> "movie:155"
    for line in list(open(path("resolved.tsv"), encoding="utf-8"))[1:]:
        title, _, last, key, name, year = line.rstrip("\r\n").split("\t")[:6]
        if ":" in key:
            ids[title] = key
            old = titles.get(key)
            titles[key] = [name, int(year) if year else None, max(last, old[2]) if old else last]
    # Added by hand since the history was last looked up.
    for line in open(path("overrides.tsv"), encoding="utf-8"):
        title, _, key = line.rstrip("\r\n").partition("\t")
        if not line.startswith("#") and re.match(r"(tv|movie):\d+$", key) and key not in titles:
            ids[title] = key
            titles[key] = [title, None, ""]

    scores, left = {}, []
    with open(path("ratings.csv"), encoding="utf-8-sig", newline="") as f:
        for r in csv.DictReader(f):
            value = r["Your rating (1-10)"].strip()
            if not value:
                continue
            key = ids.get(r["Title"])
            if key is None:
                left.append(r["Title"] + " (not on TMDB)")
            else:
                scores[key] = max(scores.get(key, 1), min(10, math.floor(float(value) + 0.5)))

    def row(key):
        kind, id_ = key.split(":")
        name, year, _ = titles[key]
        what = "movie" if kind == "movie" else "show"
        # Trakt's own ids are unknown; without them GoodWatch keys the rows by position.
        return {"type": what, what: {"title": name, "year": year, "ids": {"tmdb": int(id_)}}}

    films = [k for k in titles if k.startswith("movie")]
    history = []
    for n, key in enumerate(films, 1):
        last = titles[key][2]
        history.append({"id": n, "watched_at": last + "T06:30:00.000Z" if last else None, **row(key)})   # noon in India
    want = re.search(r"WANT_MOVIE = \{(.*?)\}", open(TASTE, encoding="utf-8").read())[1]
    want = [k for k in ("movie:" + i for i in re.findall(r"\d+", want)) if k not in titles]
    files = {
        "ratings-movies.json": [{"rating": s, **row(k)} for k, s in scores.items() if k.startswith("movie")],
        "ratings-shows.json": [{"rating": s, **row(k)} for k, s in scores.items() if k.startswith("tv")],
        "watched-history-1.json": history,
        "lists-watchlist.json": [{"type": "movie", "movie": {"title": "", "year": None, "ids": {"tmdb": int(k[6:])}}}
                                 for k in want],
    }
    with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED) as z:
        for name, rows in files.items():
            z.writestr(name, json.dumps(rows, ensure_ascii=False, indent=1))
            print(f"{len(rows):4} {name}")
    left += [titles[k][0] + " (series, not rated)" for k in titles if k.startswith("tv") and k not in scores]
    print("left out:", ", ".join(left) or "nothing")


if __name__ == "__main__":
    main()
