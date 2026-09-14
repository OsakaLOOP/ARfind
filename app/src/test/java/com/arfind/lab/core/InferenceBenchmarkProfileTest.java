package com.arfind.lab.core;

import com.arfind.lab.vision.InferenceBenchmark;
import org.json.JSONObject;
import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.Assert.*;

public class InferenceBenchmarkProfileTest {
    @Test public void profileReportsProviderCuts() throws Exception {
        Path file=Files.createTempFile("ort-profile", ".json");
        String json="[{\"cat\":\"Node\",\"dur\":10,\"args\":{\"provider\":\"QNNExecutionProvider\",\"op_name\":\"Conv\"}}"
            +",{\"cat\":\"Node\",\"dur\":4,\"args\":{\"provider\":\"CPUExecutionProvider\",\"op_name\":\"Gather\"}}"
            +",{\"cat\":\"Node\",\"dur\":6,\"args\":{\"provider\":\"QNNExecutionProvider\",\"op_name\":\"Add\"}}]";
        Files.write(file,json.getBytes(StandardCharsets.UTF_8));
        JSONObject summary=InferenceBenchmark.summarizeProfile(file.toFile());
        assertEquals(3,summary.getInt("provider_partitions"));
        assertEquals(2,summary.getInt("provider_transitions"));
        assertEquals(2,summary.getJSONObject("provider_node_events").getInt("QNNExecutionProvider"));
        Files.deleteIfExists(file);
    }
}
