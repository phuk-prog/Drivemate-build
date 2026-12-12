import unittest
from exact_route_audit import audit_route
class Policy:
    @staticmethod
    def no_entry(t):return "no" if t.get("access")=="no" else ""
    @staticmethod
    def bus_street(t):return ""
    @staticmethod
    def oneway_sign(t):return t.get("oneway",0)
class SourceTest(unittest.TestCase):
    def run_case(self,nodes,ways,source,barriers=None,restrictions=None,via=None):
        return audit_route({"ok":True,"node_ids":nodes,"way_ids":ways,"edge_ids":list(range(len(ways)))},source,barriers or {},restrictions or [],via or [],Policy)
    def test_direction(self):
        s={10:{"nodes":[(1,0,0),(2,0,0)],"tags":{"oneway":1}}}
        self.assertEqual(self.run_case([1,2],[10],s)["status"],"no_source_flag")
        self.assertEqual(self.run_case([2,1],[10],s)["flags"][0]["kind"],"source_wrong_way")
    def test_closed_and_barrier(self):
        s={10:{"nodes":[(1,0,0),(2,0,0),(3,0,0)],"tags":{"access":"no"}}}
        r=self.run_case([1,2,3],[10,10],s,{2:True})
        self.assertEqual({x["kind"] for x in r["flags"]},{"source_access","source_barrier"})
    def test_missing_or_ambiguous(self):
        self.assertEqual(self.run_case([1,2],[10],{})["status"],"unresolved")
        s={10:{"nodes":[(1,0,0),(2,0,0),(1,0,0)],"tags":{}}}
        self.assertEqual(self.run_case([1,2],[10],s)["status"],"unresolved")

    def test_via_way_no_restriction_requires_to_way(self):
        source={
            10:{"nodes":[(1,0,0),(2,0,0)],"tags":{}},
            20:{"nodes":[(2,0,0),(3,0,0)],"tags":{}},
            30:{"nodes":[(3,0,0),(4,0,0)],"tags":{}},
            40:{"nodes":[(3,0,0),(5,0,0)],"tags":{}},
        }
        restriction={"id":7,"from":10,"vias":[20],"to":30,"kind":"no_straight_on"}
        legal=self.run_case([1,2,3,5],[10,20,40],source,via=[restriction])
        self.assertEqual(legal["status"],"no_source_flag")
        illegal=self.run_case([1,2,3,4],[10,20,30],source,via=[restriction])
        self.assertEqual(illegal["flags"][0]["kind"],"source_turn")

    def test_via_way_only_restriction_checks_actual_exit(self):
        source={
            10:{"nodes":[(1,0,0),(2,0,0)],"tags":{}},
            20:{"nodes":[(2,0,0),(3,0,0)],"tags":{}},
            30:{"nodes":[(3,0,0),(4,0,0)],"tags":{}},
            40:{"nodes":[(3,0,0),(5,0,0)],"tags":{}},
        }
        restriction={"id":8,"from":10,"vias":[20],"to":30,"kind":"only_straight_on"}
        legal=self.run_case([1,2,3,4],[10,20,30],source,via=[restriction])
        self.assertEqual(legal["status"],"no_source_flag")
        illegal=self.run_case([1,2,3,5],[10,20,40],source,via=[restriction])
        self.assertEqual(illegal["flags"][0]["kind"],"source_turn")


    def test_repeated_node_resolves_when_the_traced_edge_is_unique(self):
        source={10:{"nodes":[(1,0,0),(2,0,0),(3,0,0),(2,0,0),(4,0,0)],"tags":{}}}
        result=self.run_case([1,2],[10],source)
        self.assertEqual(result["status"],"no_source_flag")

    def test_non_adjacent_way_nodes_do_not_claim_source_edge(self):
        source={10:{"nodes":[(1,0,0),(2,0,0),(3,0,0)],"tags":{}}}
        result=self.run_case([1,3],[10],source)
        self.assertEqual(result["status"],"unresolved")
        self.assertEqual(result["unresolved"][0]["reason"],"source edge missing or ambiguous")

    def test_banned_turn(self):
        s={10:{"nodes":[(1,0,0),(2,0,0)],"tags":{}},11:{"nodes":[(2,0,0),(3,0,0)],"tags":{}}}
        r=self.run_case([1,2,3],[10,11],s,restrictions=[{"from":10,"via":2,"to":11,"kind":"no_left_turn"}])
        self.assertEqual(r["flags"][0]["kind"],"source_turn")
if __name__=="__main__":unittest.main()
