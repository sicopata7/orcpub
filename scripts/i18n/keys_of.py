import json, sys
for f in sys.argv[1:]:
    data = json.load(open(f, encoding="utf-8"))
    print(f, "->", [e["key"] for e in data])
