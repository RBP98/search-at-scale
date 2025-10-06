package com.example.search;

import java.util.Base64;


import io.grpc.stub.StreamObserver;
import org.opensearch.client.RequestOptions;
import org.opensearch.client.RestHighLevelClient;
import org.opensearch.search.SearchHit;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.index.query.RangeQueryBuilder;
import org.opensearch.index.query.MultiMatchQueryBuilder;
import org.opensearch.index.query.functionscore.FunctionScoreQueryBuilder;
import org.opensearch.index.query.functionscore.ScoreFunctionBuilders;
import org.opensearch.search.sort.SortOrder;
import org.opensearch.script.Script;
import org.opensearch.script.ScriptType;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

public class SearchServiceImpl extends com.example.search.SearchServiceGrpc.SearchServiceImplBase {
    private final RestHighLevelClient os;
    private final RedisCache cache;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String readAlias = System.getenv().getOrDefault("OS_READ_ALIAS", "products_read");
    private final double popFactor = Double.parseDouble(System.getenv().getOrDefault("POP_FACTOR", "0.01"));
    private final double ratingFactor = Double.parseDouble(System.getenv().getOrDefault("RATING_FACTOR", "1.0"));
    // top of class
    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(SearchServiceImpl.class);

// Set OS_FIELD_PREFIX=source.payload. in compose.
    // 1) Prefix: default to payload.
    private final String FP = System.getenv().getOrDefault("OS_FIELD_PREFIX", "payload.");

    private final String F_TITLE    = FP + "title";
    private final String F_BRAND    = FP + "brand";
    private final String F_CATEGORY = FP + "category";
    private final String F_DESC     = FP + "description";
    private final String F_PRICE    = FP + "price";
    private final String F_RATING   = FP + "rating";
    private final String F_POP      = FP + "popularity";
    private final String F_BRAND_KW = F_BRAND + ".keyword";

    private final String cacheVer = System.getenv().getOrDefault("CACHE_VER", "v1");
    private static final String CACHE_NS = "srch"; // namespace for all keys


    public SearchServiceImpl(RestHighLevelClient os, RedisCache cache) { this.os = os; this.cache = cache; }

    @Override
    public void search(com.example.search.SearchRequest req,
                       io.grpc.stub.StreamObserver<com.example.search.SearchResponse> obs) {
        boolean responded = false;
        try {
            var canon = normalize(req);
            boolean bypass = "1".equals(System.getenv("CACHE_BYPASS"));
            com.example.search.SearchResponse out;

            if (bypass) {
                out = runQuery(canon);
            } else {
                String key = cacheKey(canon);

                String cached = cache.get(key);
                if (cached != null) {
                    LOG.info("CACHE HIT key={}", key);
                    out = deserialize(cached);
                } else {
                    boolean haveLock = cache.tryLock("lock:" + key, 1000); // 1s
                    if (!haveLock) {
                        Thread.sleep(60);
                        cached = cache.get(key);
                        if (cached != null) {
                            LOG.info("CACHE HIT_AFTER_WAIT key={}", key);
                            out = deserialize(cached);
                        } else {
                            LOG.info("CACHE MISS key={}", key);
                            out = runQuery(canon);
                            cache.set(key, serialize(out), RedisCache.ttlWithJitter(12 * 60));
                        }
                    } else {
                        LOG.info("CACHE MISS key={}", key);
                        out = runQuery(canon);
                        cache.set(key, serialize(out), RedisCache.ttlWithJitter(12 * 60));
                    }
                }
            }

            // send exactly once
            obs.onNext(out);
            obs.onCompleted();
            responded = true;
        } catch (Exception e) {
            LOG.error("Search failed", e);
            if (!responded) {
                obs.onError(io.grpc.Status.INTERNAL
                        .withDescription(e.getMessage())
                        .withCause(e)
                        .asRuntimeException());
            } else {
                // we already completed the stream; never call onError now
                LOG.warn("Error after stream closed; ignoring");
            }
        }
    }


    private com.example.search.SearchRequest normalize(com.example.search.SearchRequest r) {
        var b = r.toBuilder();
        if (r.getPageSize() <= 0) b.setPageSize(20);
        if (r.getPage() < 0) b.setPage(0);
        b.setQ(r.getQ().trim().toLowerCase());
        return b.build();
    }

    private String cacheKey(com.example.search.SearchRequest r) throws Exception {
        String raw = String.join("|",
                "q="+r.getQ(),
                "p="+r.getPage(),
                "sz="+r.getPageSize(),
                "cat="+r.getCategory(),
                "brand="+r.getBrand(),
                "mi="+r.getMinPrice(),
                "ma="+r.getMaxPrice()
        );
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] h = md.digest(raw.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte x: h) sb.append(String.format("%02x", x));
        return CACHE_NS + ":" + cacheVer + ":" + sb;
    }

    private SearchResponse runQuery(SearchRequest reqProto) throws Exception {
        int from = reqProto.getPage() * reqProto.getPageSize();

        // multi-match on payload.* fields
        MultiMatchQueryBuilder mm = QueryBuilders.multiMatchQuery(reqProto.getQ())
                .field(F_TITLE, 3.0f)
                .field(F_BRAND, 2.0f)
                .field(F_DESC, 1.0f)
                .field(F_CATEGORY, 1.5f)
                .type(MultiMatchQueryBuilder.Type.BEST_FIELDS)
                .fuzziness("AUTO");

        BoolQueryBuilder bool = QueryBuilders.boolQuery().must(mm);

        // optional exact brand boost; harmless if field doesn't exist (it's a should with MSM=0)
        try {
            bool.should(QueryBuilders.termQuery(F_BRAND_KW, reqProto.getQ()).caseInsensitive(true).boost(2.0f));
        } catch (Throwable ignore) { }

        // Filters - use match() for analyzed text; use .keyword if you later add it
        if (!reqProto.getCategory().isEmpty())
            bool.filter(QueryBuilders.matchQuery(F_CATEGORY, reqProto.getCategory()));

        if (!reqProto.getBrand().isEmpty())
            bool.filter(QueryBuilders.matchQuery(F_BRAND, reqProto.getBrand()));

        if (reqProto.getMinPrice() > 0 || reqProto.getMaxPrice() > 0) {
            RangeQueryBuilder r = QueryBuilders.rangeQuery(F_PRICE);
            if (reqProto.getMinPrice() > 0) r.gte(reqProto.getMinPrice());
            if (reqProto.getMaxPrice() > 0) r.lte(reqProto.getMaxPrice());
            bool.filter(r);
        }

        Map<String,Object> params = new HashMap<>();
        params.put("pop", popFactor);
        params.put("rate", ratingFactor);

        String script =
                "double pop  = (doc['" + F_POP + "'].size()!=0 ? doc['" + F_POP + "'].value : 0);"
                        + "double rate = (doc['" + F_RATING + "'].size()!=0 ? doc['" + F_RATING + "'].value : 0);"
                        + "return _score + params.pop * pop + params.rate * rate;";

        FunctionScoreQueryBuilder fs = QueryBuilders.functionScoreQuery(
                bool, ScoreFunctionBuilders.scriptFunction(new Script(ScriptType.INLINE, "painless", script, params))
        );

        SearchSourceBuilder src = new SearchSourceBuilder()
                .query(fs)
                .from(from)
                .size(reqProto.getPageSize())
                .fetchSource(
                        new String[]{ F_TITLE, F_BRAND, F_CATEGORY, F_PRICE, F_RATING, F_POP, "id", FP + "id" },
                        new String[]{}
                )
                .sort("_score", SortOrder.DESC);

        LOG.info("SEARCH QUERY: {}", src);

        var sreq  = new org.opensearch.action.search.SearchRequest(readAlias).source(src);
        var sresp = os.search(sreq, RequestOptions.DEFAULT);

        var out = SearchResponse.newBuilder();
        out.setTotal((int) sresp.getHits().getTotalHits().value);

        for (SearchHit h : sresp.getHits().getHits()) {
            var srcMap = h.getSourceAsMap();

            String title     = asString(getAtPath(srcMap,F_TITLE));
            String brand     = asString(getAtPath(srcMap, F_BRAND));
            String category  = asString(getAtPath(srcMap, F_CATEGORY));
            double price     = asDouble(getAtPath(srcMap, F_PRICE));
            double rating    = asDouble(getAtPath(srcMap, F_RATING));
            int popularity   = asInt(getAtPath(srcMap, F_POP));

            // try top-level id, then payload.id
            String id = asString(srcMap.get("id"));
            if (id.isEmpty()) id = asString(getAtPath(srcMap, FP + "id"));

            var p = Product.newBuilder()
                    .setId(id)
                    .setTitle(title)
                    .setBrand(brand)
                    .setCategory(category)
                    .setPrice(price)
                    .setRating(rating)
                    .setPopularity(popularity)
                    .build();

            out.addProducts(p);
        }

        int n = sresp.getHits().getHits().length;
        LOG.info("HITS={}", n);
        if (n > 0) {
            var first = sresp.getHits().getAt(0).getSourceAsMap();
            LOG.info("FIRST_TITLE={}", asString(getAtPath(first, F_TITLE)));
        }

        return out.build();
    }


    private String serialize(com.example.search.SearchResponse r) {
        return Base64.getEncoder().encodeToString(r.toByteArray());
    }
    private com.example.search.SearchResponse deserialize(String s) throws Exception {
        byte[] b = Base64.getDecoder().decode(s);
        return com.example.search.SearchResponse.parseFrom(b);
    }

    // 2) Helpers to read nested _source via dotted paths like "payload.title"
    @SuppressWarnings("unchecked")
    private static Object getAtPath(Map<String, Object> src, String dotted) {
        Object cur = src;
        for (String part : dotted.split("\\.")) {
            if (!(cur instanceof Map)) return null;
            cur = ((Map<String, Object>) cur).get(part);
            if (cur == null) return null;
        }
        return cur;
    }
    private static String asString(Object o) { return o == null ? "" : String.valueOf(o); }
    private static double asDouble(Object o) {
        if (o == null) return 0d;
        try { return Double.parseDouble(o.toString()); } catch (Exception e) { return 0d; }
    }
    private static int asInt(Object o) {
        if (o == null) return 0;
        try { return (int) Math.round(Double.parseDouble(o.toString())); } catch (Exception e) { return 0; }
    }
}