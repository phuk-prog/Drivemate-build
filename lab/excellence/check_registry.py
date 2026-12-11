import json
from pathlib import Path
from excellence_gate import OPS, expected_metrics
def main():
    t=json.loads(Path(__file__).with_name("targets.json").read_text())
    assert t["schema"]==1
    features=t["features"]
    ids=[f["id"] for f in features]
    assert len(ids)==len(set(ids)) and ids
    for f in features:
        assert f["metrics"] or f["scope"]=="scope_review", f["id"]
    metrics=expected_metrics(t)
    names=[m["id"] for m in metrics]
    assert len(names)==len(set(names)) and names
    for m in metrics:
        assert m["op"] in OPS and m["min_samples"]>0 and m["unit"] and m["statistic"]
    print(f"Registry valid: {len(ids)} features, {len(names)} unique metrics; targets {t['status']}")
if __name__=="__main__": main()
