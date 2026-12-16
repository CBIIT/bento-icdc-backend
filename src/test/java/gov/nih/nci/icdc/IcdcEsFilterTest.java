package gov.nih.nci.icdc;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import gov.nih.nci.bento.service.ESService;
import org.apache.http.util.EntityUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.opensearch.client.Request;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IcdcEsFilterTest {
    private ESService service;
    private IcdcEsFilter filter;

    @BeforeEach
    void setUp() throws IOException {
        service = mock(ESService.class);
        doCallRealMethod().when(service).collectPage(
            any(JsonObject.class), any(String[][].class), isNull(), anyInt(), eq(0));
        filter = new IcdcEsFilter(service);
        filter.esService = service;
    }

    private JsonObject response(String source) {
        return JsonParser.parseString(
            "{\"timed_out\":false,\"_shards\":{\"failed\":0},\"hits\":{\"hits\":" + source + "}}"
        ).getAsJsonObject();
    }

    @Test
    void returnsIndexedFieldsAndBuildsFilteredPaginatedQuery() throws Exception {
        JsonObject response = response("""
            [{"_source":{"study_code":"S1","file_format":"BAM","reference_id":null,
            "mapping_status":"unmatched","initial_region":"chr1:1..10",
            "inspected_file_uuid":["a","b"]}}]
            """);
        when(service.send(any())).thenReturn(response);
        when(service.collectPage(eq(response), any(String[][].class), eq(2))).thenCallRealMethod();
        List<Map<String, Object>> results = filter.jbrowseReferences(Map.of(
            "study_code", List.of("S1"), "file_format", List.of("BAM"), "first", 2, "offset", 1
        ));
        assertEquals(1, results.size());
        assertNull(results.get(0).get("reference_id"));
        assertEquals("unmatched", results.get(0).get("mapping_status"));
        assertEquals("chr1:1..10", results.get(0).get("initial_region"));
        assertEquals(List.of("a", "b"), results.get(0).get("inspected_file_uuid"));
        ArgumentCaptor<Request> request = ArgumentCaptor.forClass(Request.class);
        verify(service).send(request.capture());
        assertEquals("/reference/_search", request.getValue().getEndpoint());
        JsonObject query = JsonParser.parseString(EntityUtils.toString(
            request.getValue().getEntity())).getAsJsonObject();
        assertEquals(2, query.get("size").getAsInt());
        assertEquals(1, query.get("from").getAsInt());
        assertEquals(JsonParser.parseString("""
            [{"terms":{"study_code":["S1"]}},{"terms":{"file_format":["BAM"]}}]
            """), query.getAsJsonObject("query").getAsJsonObject("bool").get("filter"));
    }

    @Test
    void supportsEmptyResultsAndLegacyScalarUuid() throws Exception {
        JsonObject empty = response("[]");
        JsonObject legacy = response("[{\"_source\":{\"inspected_file_uuid\":\"a\"}}]");
        when(service.send(any())).thenReturn(empty, legacy);
        when(service.collectPage(any(JsonObject.class), any(String[][].class), eq(100)))
            .thenCallRealMethod();
        assertTrue(filter.jbrowseReferences(Map.of()).isEmpty());
        assertEquals(List.of("a"), filter.jbrowseReferences(Map.of()).get(0).get("inspected_file_uuid"));
    }

    @Test
    void rejectsInvalidPaginationAndPropagatesSearchFailures() throws Exception {
        for (Map<String, Object> args : List.<Map<String, Object>>of(
                Map.of("first", 0), Map.of("offset", -1), Map.of("first", 10001),
                Map.of("first", 100, "offset", Integer.MAX_VALUE))) {
            assertThrows(IllegalArgumentException.class, () -> filter.jbrowseReferences(args));
        }
        verifyNoInteractions(service);
        when(service.send(any())).thenThrow(new IOException("search failed"));
        assertThrows(IOException.class, () -> filter.jbrowseReferences(Map.of()));
    }

    @Test
    void rejectsTimedOutOrPartialSearchResults() throws Exception {
        JsonObject timeout = response("[]");
        timeout.addProperty("timed_out", true);
        JsonObject partial = response("[]");
        partial.getAsJsonObject("_shards").addProperty("failed", 1);
        when(service.send(any())).thenReturn(timeout, partial);
        assertThrows(IOException.class, () -> filter.jbrowseReferences(Map.of()));
        assertThrows(IOException.class, () -> filter.jbrowseReferences(Map.of()));
    }
}
