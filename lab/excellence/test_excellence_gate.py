import unittest
from copy import deepcopy
from excellence_gate import validate

class GateTest(unittest.TestCase):
    def setUp(self):
        self.t={"schema":1,"status":"approved","profile":"test","features":[{"scope":"applicable","metrics":[{"id":"a","unit":"ms","op":"lte","target":10,"statistic":"p95","min_samples":100}]}]}
        self.r={"schema":1,"commit":"a"*40,"dataset_sha256":"b"*64,"engine_version":"1","device":"test","network_profile":"test","profile":"test","run_id":"1","execution_success":True,"metrics":[{"id":"a","unit":"ms","statistic":"p95","samples":100,"failures":0,"timeouts":0,"value":9}]}
    def test_pass(self):
        self.assertEqual(validate(self.t,self.r)["quality"],"excellent")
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
        self.assertEqual(validate(self.t,self.r)["quality"],"below_excellent")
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
if __name__=="__main__": unittest.main()
