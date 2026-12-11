import json
from pathlib import Path
from excellence_gate import OPS, expected_metrics
def main():
    t=json.loads(Path(__file__).with_name("targets.json").read_text())
    assert t["schema"]==1 and t["status"]=="approved"
    features=t["features"]
    ids=[f["id"] for f in features]
    assert len(ids)==len(set(ids))==41
    assert set(t["profiles"])=={"aosp-api29","aosp-api35"}
    for key,p in t["profiles"].items():
        assert p["api"]==int(key.removeprefix("aosp-api"))
        assert p["system_image"]==f"system-images;android-{p['api']};default;x86_64"
        assert p["target"]=="default" and p["abi"]=="x86_64"
    for f in features:
        assert f["scope"] in ("applicable","not_applicable") and f["scope_reason"]
        assert bool(f["metrics"])==(f["scope"]=="applicable"),f["id"]
    all_metrics=[m for f in features for m in f["metrics"]]+t["cross_cutting"]
    names=[m["id"] for m in all_metrics]
    assert len(names)==len(set(names))==66
    for m in all_metrics:
        assert m["op"] in OPS and m["min_samples"]>0 and m["unit"] and m["statistic"]
        assert all(m[k] for k in ("fixture","oracle","observation","target_basis"))
        if m["statistic"]=="count": assert m["min_samples"]>=50
        if m["statistic"]=="rate" and 0<m["target"]<1: assert m["confidence"]=="wilson_one_sided_95"
    assert len(expected_metrics(t))==65
    print("Registry valid: 41 features; 66 criteria (65 internal, 1 external); both AOSP profiles specified")
if __name__=="__main__": main()
