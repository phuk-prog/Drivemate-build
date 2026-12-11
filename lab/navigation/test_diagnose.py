"""Unit tests for diagnose.py on a tiny synthetic OSM file.  python3 -m unittest test_diagnose  (needs pip osmium)"""
import tempfile
import unittest
from pathlib import Path

import osmium

import diagnose

# A T junction: west road 1 (nodes 1-2), east road 2 (2-3, oneway eastbound), north road 3 (2-4, private),
# restriction: no left turn from way 1 into way 3 at node 2.
N = {1: (53.4080, -2.1600), 2: (53.4080, -2.1570), 3: (53.4080, -2.1540), 4: (53.4110, -2.1570),
     5: (53.4060, -2.1600)}


def build(path):
    w = osmium.SimpleWriter(str(path))
    for nid, (lat, lon) in N.items():
        w.add_node(osmium.osm.mutable.Node(id=nid, location=(lon, lat), version=1, tags={}))
    w.add_way(osmium.osm.mutable.Way(id=1, nodes=[1, 2], version=1, tags={'highway': 'residential'}))
    w.add_way(osmium.osm.mutable.Way(id=2, nodes=[2, 3], version=1, tags={'highway': 'residential', 'oneway': 'yes'}))
    w.add_way(osmium.osm.mutable.Way(id=3, nodes=[2, 4], version=1, tags={'highway': 'service', 'access': 'private'}))
    # way 4: a slip road from node 5 merging into node 2 (one-way), with a no_right_turn onto way 1 that ends at 2
    w.add_way(osmium.osm.mutable.Way(id=4, nodes=[5, 2], version=1, tags={'highway': 'tertiary_link', 'oneway': 'yes'}))
    w.add_relation(osmium.osm.mutable.Relation(
        id=8, version=1, members=[('w', 4, 'from'), ('n', 2, 'via'), ('w', 1, 'to')],
        tags={'type': 'restriction', 'restriction': 'no_right_turn'}))
    w.add_relation(osmium.osm.mutable.Relation(
        id=9, version=1, members=[('w', 1, 'from'), ('n', 2, 'via'), ('w', 3, 'to')],
        tags={'type': 'restriction', 'restriction': 'no_left_turn'}))
    w.close()


class DiagnoseTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        pbf = Path(cls.tmp.name, 't.osm.pbf')
        build(pbf)
        r = diagnose.Reader(None)
        r.apply_file(str(pbf), locations=True)
        cls.net = diagnose.Net(r)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def kinds(self, nodes):
        probs, _ = self.net.problems([list(N[n]) for n in nodes])
        return sorted(p['kind'] for p in probs)

    def test_legal_route_is_clean(self):
        self.assertEqual(self.kinds([1, 2, 3]), [])

    def test_wrong_way(self):
        self.assertEqual(self.kinds([3, 2, 1]), ['wrong-way'])

    def test_merge_is_not_a_turn(self):
        # Driving 1 -> 2 -> 3 passes the merge of way 4 at node 2: never a turn from 4 onto 1.
        self.assertEqual(self.kinds([1, 2, 3]), [])

    def test_private_road_and_banned_turn(self):
        self.assertEqual(self.kinds([1, 2, 4]), ['banned-turn', 'no-entry'])


if __name__ == '__main__':
    unittest.main()
