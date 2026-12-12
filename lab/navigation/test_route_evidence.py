import json
import tempfile
import unittest
from pathlib import Path
from route_evidence import audit, ENGINES

class EvidenceTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.d=Path(self.tmp.name)
        self.rows=[{"id":"p0","ok":True,"ms":5,"distance_m":42,"duration_s":3,"geometry":[[0,0],[0,1]]}]
        self.write("pairs.json",[{"id":"p0","o":[0,0],"d":[0,1]}])
        self.diag={"rules":{e:{} for e in ENGINES},"quality":{e:{"p0":{"uturns":0,"service_m":0}} for e in ENGINES}}
        self.write("diagnose.json",self.diag)
        for e in ENGINES:self.write(e+".json",{"engine":e,"rows":self.rows})
    def tearDown(self):self.tmp.cleanup()
    def write(self,n,d): (self.d/n).write_text(json.dumps(d))
    def test_complete(self):self.assertTrue(audit(self.d,1)["valid"])
    def test_missing_diagnosis(self):
        self.diag["quality"]["drivemate"]={}
        self.write("diagnose.json",self.diag)
        self.assertFalse(audit(self.d,1)["valid"])
    def test_duplicate_rows(self):
        self.write("drivemate.json",{"engine":"drivemate","rows":self.rows*2})
        self.assertFalse(audit(self.d,1)["valid"])
    def test_missing_engine(self):
        (self.d/"osrm.json").unlink()
        self.assertFalse(audit(self.d,1)["valid"])
    def test_no_route_kept_in_denominator(self):
        self.write("drivemate.json",{"engine":"drivemate","rows":[{"id":"p0","ok":False,"ms":4}]})
        r=audit(self.d,1)
        self.assertTrue(r["valid"])
        self.assertEqual(r["counts"]["drivemate"],{"attempted":1,"routed":0,"reported_violations":0})
    def test_missing_latency(self):
        del self.rows[0]["ms"]
        self.write("drivemate.json",{"engine":"drivemate","rows":self.rows})
        self.assertFalse(audit(self.d,1)["valid"])
if __name__=="__main__":unittest.main()
