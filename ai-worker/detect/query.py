"""Counting queries over detection runs (artifacts, not the DB).

Answers "how many X?", "did X change?", "where are the new ones?" from
stored detection JSON — with score floors stated, never hidden.
"""


def count_by_class(objects, min_score=0.0):
    """{class: count} over objects with score >= min_score."""
    if not (0 <= min_score < 1.0):
        raise ValueError("min_score must be in [0, 1)")
    counts = {}
    for o in objects:
        if float(o.get("score", 0.0)) >= min_score:
            counts[o["class"]] = counts.get(o["class"], 0) + 1
    return counts


def delta_counts(before_objects, after_objects, min_score=0.0):
    """Per-class before/after counts + delta. Association-free (counts only);
    use spatial matching (below) for object-level new/gone claims."""
    b = count_by_class(before_objects, min_score)
    a = count_by_class(after_objects, min_score)
    out = {}
    for cls in sorted(set(b) | set(a)):
        out[cls] = {"before": b.get(cls, 0), "after": a.get(cls, 0),
                    "delta": a.get(cls, 0) - b.get(cls, 0)}
    return out


def _center(o):
    box = o.get("box", o)
    return (float(box["cx"]), float(box["cy"]))


def match_new(before_objects, after_objects, radius_px=25.0, min_score=0.0):
    """After-objects with no before-object of the SAME class within radius.
    Returns the unmatched (new) objects. Radius and floor are explicit args."""
    if radius_px <= 0:
        raise ValueError("radius_px must be positive")
    b = [o for o in before_objects if float(o.get("score", 0.0)) >= min_score]
    new = []
    for o in [x for x in after_objects if float(x.get("score", 0.0)) >= min_score]:
        ox, oy = _center(o)
        matched = any(p["class"] == o["class"]
                      and ((ox - _center(p)[0]) ** 2 + (oy - _center(p)[1]) ** 2) ** 0.5 <= radius_px
                      for p in b)
        if not matched:
            new.append(o)
    return new
