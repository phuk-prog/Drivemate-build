package com.drivemate.app;

import static org.junit.Assert.*;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Independent exhaustive tiny-DAG path oracle; no comparator consensus or production road claim. */
public class DmTileEngineOracleTest {
    private static final int N=6, LAT=51_000_000, LON=10_000;
    private static final String CELL="1020_0";
    private static final class Edge {
        final int from,to,seconds;
        final long id;
        Edge(int a,int b,int s,long id){from=a;to=b;seconds=s;this.id=id;}
    }
    private static GeoMath.Point pos(int i){return new GeoMath.Point(LAT/1e6,(LON+i*100)/1e6);}
    private static int exhaustive(List<Edge> edges,int node,int prev,boolean ban,int cost){
        if(node==N-1)return cost;
        int best=Integer.MAX_VALUE;
        for(Edge e:edges)if(e.from==node && !(ban && prev==0 && node==1 && e.to==5)){
            best=Math.min(best,exhaustive(edges,e.to,node,ban,cost+e.seconds));
        }
        return best;
    }
    @Test public void deterministicDirectedPathAndTurnRestrictionOracle() throws Exception {
        Random random=new Random(20261211L);
        for(int scenario=0;scenario<100;scenario++){
            boolean ban=scenario%2==0;
            List<Edge> edges=new ArrayList<>();
            long id=1;
            for(int a=0;a<N-1;a++)for(int b=a+1;b<N;b++){
                if((a==0&&b==2)||(a==2&&b==5)||(a==0&&b==1)||(a==1&&b==5)||random.nextBoolean())
                    edges.add(new Edge(a,b,5+random.nextInt(30),id++));
            }
            JSONArray nodes=new JSONArray(),features=new JSONArray();
            long incoming=0,outgoing=0;
            for(Edge e:edges){
                if(e.from==0&&e.to==1)incoming=e.id;
                if(e.from==1&&e.to==5)outgoing=e.id;
                features.put(new JSONArray().put(e.id).put(new JSONObject().put("highway","primary")).put(new JSONArray()).put(new JSONArray()));
            }
            for(int n=0;n<N;n++){
                JSONArray outgoingEdges=new JSONArray(),rules=new JSONArray();
                for(Edge e:edges)if(e.from==n)outgoingEdges.put(new JSONArray().put(e.id).put(e.to+1).put(CELL).put(e.id).put(100_000).put(e.seconds*1000));
                if(ban&&n==1)rules.put(new JSONArray().put(incoming).put(outgoing).put(1));
                nodes.put(new JSONArray().put(n+1).put(LAT).put(LON+n*100).put(outgoingEdges).put(rules));
            }
            JSONObject tile=new JSONObject().put("nodes",nodes).put("features",features).put("places",new JSONArray());
            DmTileEngine engine=new DmTileEngineJoinTest.Pack(Collections.singletonMap(CELL,tile),false).engine();
            DmTileEngine.Route actual=engine.route(pos(0),pos(5));
            assertEquals(Long.valueOf(1),actual.nodeIds.get(0));
            assertEquals(Long.valueOf(6),actual.nodeIds.get(actual.nodeIds.size()-1));
            int searchCost=0;
            int prev=-1,node=0;
            for(long edge:actual.edgeIds){
                Edge match=null;
                for(Edge e:edges)if(e.id==edge){match=e;break;}
                assertNotNull(match);
                assertEquals(node,match.from);
                assertFalse("prohibited transition",ban&&prev==0&&node==1&&match.to==5);
                searchCost+=match.seconds;prev=node;node=match.to;
            }
            assertEquals("scenario "+scenario,exhaustive(edges,0,-1,ban,0),searchCost);
        }
    }
}
