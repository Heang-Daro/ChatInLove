package org.dr.service.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON table export strategy producing a pretty-printed metadata + rows envelope.
 */
@Component
@RequiredArgsConstructor
public class JsonTableExportStrategy implements TableExportStrategy {

    private final ObjectMapper objectMapper;

    @Override
    public String format() {
        return "json";
    }

    @Override
    public String fileExtension() {
        return "json";
    }

    @Override
    public String contentType() {
        return "application/json; charset=UTF-8";
    }

    @Override
    public byte[] export(String tableName, List<String> columnNames, List<Map<String, Object>> rows) {
        try {
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("table", tableName);
            envelope.put("exportedAt", Instant.now().toString());
            envelope.put("rowCount", rows.size());
            envelope.put("columns", columnNames);
            envelope.put("rows", rows);
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(envelope);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize JSON export", e);
        }
    }
}
