import unittest
from pathlib import Path
from copy import deepcopy
from excellence_gate import validate, validate_matrix, wilson_bound, canonical, digest

class GateTest(unittest.TestCase):
    def setUp(self):
        self.t={"schema":1,"status":"approved","profile":"test","features":[{"scope":"applicable","metrics":[{"id":"a","unit":"ms","op":"lte","target":10,"statistic":"p95","min_samples":100}]}]}
        self.r={"schema":1,"commit":"a"*40,"dataset_sha256":"b"*64,"engine_version":"1","device":"test","network_profile":"test","profile":"test","run_id":"1","execution_success":True,"metrics":[{"id":"a","unit":"ms","statistic":"p95","samples":100,"failures":0,"timeouts":0,"value":9}]}
    def evidence(self, value=9):
        context={k:self.r[k] for k in ("commit","dataset_sha256","engine_version","device","network_profile","profile","run_id")}
        if "profile_sha256" in self.r: context["profile_sha256"]=self.r["profile_sha256"]
        raw=canonical({"schema":1,**context,"engine_sha256":"c"*64,"metrics":{"a":[{"id":str(i),"value":value,"status":"ok"} for i in range(100)]}})
        binding={**context,"engine_sha256":"c"*64,"raw_sha256":digest(raw),"targets_sha256":digest(canonical(self.t))}
        return raw,binding
    def test_pass(self):
        self.assertEqual(validate(self.t,self.r,*self.evidence())["quality"],"excellent")
    def test_missing_raw(self):
        self.assertEqual(validate(self.t,self.r)["quality"],"unverified")
    def test_mismatched_raw(self):
        raw,binding=self.evidence()
        self.assertEqual(validate(self.t,self.r,raw+b" ",binding)["integrity"],"invalid")
    def test_unpinned_engine(self):
        raw,binding=self.evidence()
        binding["engine_sha256"]="latest"
        self.assertEqual(validate(self.t,self.r,raw,binding)["integrity"],"invalid")
    def test_fabricated_aggregate(self):
        self.assertEqual(validate(self.t,self.r,*self.evidence(11))["integrity"],"invalid")
    def test_changed_registry(self):
        raw,binding=self.evidence()
        self.t["features"][0]["metrics"][0]["target"]=100
        self.assertEqual(validate(self.t,self.r,raw,binding)["integrity"],"invalid")
    def test_wrong_run(self):
        raw,binding=self.evidence()
        self.r["run_id"]="2"
        self.assertEqual(validate(self.t,self.r,raw,binding)["integrity"],"invalid")
    def test_bad_inputs(self):
        for change in ("missing","duplicate","nan","short","failed","wrong_unit","wrong_profile","wrong_sha"):
            with self.subTest(change=change):
                r=deepcopy(self.r)
                if change=="missing": r["metrics"]=[]
                elif change=="duplicate": r["metrics"]*=2
                elif change=="nan": r["metrics"][0]["value"]=float("nan")
                elif change=="short": r["metrics"][0]["samples"]=1
                elif change=="failed": r["execution_success"]=False
                elif change=="wrong_unit": r["metrics"][0]["unit"]="s"
                elif change=="wrong_profile": r["profile"]="other"
                elif change=="wrong_sha": r["commit"]="bad"
                self.assertEqual(validate(self.t,r)["integrity"],"invalid")
    def test_below(self):
        self.r["metrics"][0]["value"]=11
        self.assertEqual(validate(self.t,self.r,*self.evidence(11))["quality"],"below_excellent")
    def test_proposed_cannot_pass(self):
        self.t["status"]="proposed_pending_calibration"
        self.assertEqual(validate(self.t,self.r)["quality"],"unverified")
    def test_empty_targets(self):
        self.t["features"]=[]
        self.r["metrics"]=[]
        self.assertEqual(validate(self.t,self.r)["integrity"],"invalid")
    def test_empty_applicable_feature(self):
        self.t["features"].append({"id":"empty","scope":"applicable","metrics":[]})
        self.assertEqual(validate(self.t,self.r)["integrity"],"invalid")
    def test_unresolved_scope(self):
        self.t["features"][0]["scope"]="applicable_pending_review"
        self.assertEqual(validate(self.t,self.r)["integrity"],"invalid")
    def test_matrix_requires_both(self):
        self.t.pop("profile")
        self.t["profiles"]={p:{"report_network_profile":"test"} for p in ("aosp-api29","aosp-api35")}
        rows=[]
        for p in self.t["profiles"]:
            self.r["profile"]=p
            self.r["profile_sha256"]=digest(canonical(self.t["profiles"][p]))
            self.r["run_id"]=p
            raw,binding=self.evidence()
            rows.append((deepcopy(self.r),raw,binding))
        self.assertEqual(validate_matrix(self.t,rows)["quality"],"excellent")
        self.assertEqual(validate_matrix(self.t,rows[:1])["quality"],"unverified")
        self.assertEqual(validate_matrix(self.t,rows+rows[:1])["integrity"],"invalid")
        self.r["commit"]="d"*40
        raw,binding=self.evidence()
        self.assertEqual(validate_matrix(self.t,[rows[0],(self.r,raw,binding)])["integrity"],"invalid")
    def test_external_metric_excluded(self):
        self.t["cross_cutting"]=[{"id":"battery","scope":"external_only"}]
        self.assertEqual(validate(self.t,self.r,*self.evidence())["quality"],"excellent")
    def test_confidence(self):
        self.assertLess(wilson_bound(1000,1000),0.999)
        self.assertGreater(wilson_bound(3000,3000),0.999)
        self.assertGreater(wilson_bound(0,1000,upper=True),0.001)
    def test_emulator_executable_not_path_dependent(self):
        script=Path(__file__).with_name("check_emulator_profile.sh").read_text()
        self.assertIn('"$ANDROID_HOME/emulator/source.properties"',script)
        self.assertNotIn('emulator/emulator" -version',script)
        self.assertNotIn("\\nemulator -version",script)
    def test_confidence_gate(self):
        m=self.t["features"][0]["metrics"][0]
        m.update(unit="fraction",op="gte",target=0.999,statistic="rate",confidence="wilson_one_sided_95")
        self.r["metrics"][0].update(unit="fraction",statistic="rate",value=1)
        self.assertEqual(validate(self.t,self.r,*self.evidence(1))["quality"],"below_excellent")

if __name__=="__main__": unittest.main()
