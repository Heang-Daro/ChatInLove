package org.dr.service.export;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * CSV table export strategy with UTF-8 BOM and spreadsheet formula-injection protection.
 */
@Component
public class CsvTableExportStrategy implements TableExportStrategy {

    @Override
    public String format() {
        return "csv";
    }

    @Override
    public String fileExtension() {
        return "csv";
    }

    @Override
    public String contentType() {
        return "text/csv; charset=UTF-8";
    }

    @Override
    public byte[] export(String tableName, List<String> columnNames, List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder();
        // UTF-8 BOM so Microsoft Excel renders Khmer/Unicode text properly
        sb.append('\uFEFF');
        for (int i = 0; i < columnNames.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(escapeCsv(columnNames.get(i)));
        }
        sb.append("\r\n");

        for (Map<String, Object> row : rows) {
            for (int i = 0; i < columnNames.size(); i++) {
                if (i > 0) sb.append(',');
                Object val = row.get(columnNames.get(i));
                sb.append(escapeCsv(val != null ? String.valueOf(val) : ""));
            }
            sb.append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String escapeCsv(String value) {
        if (value == null) return "";
        String safe = value;
        // Mitigate spreadsheet formula injection when CSV is opened in Excel/LibreOffice
        if (!safe.isEmpty()) {
            char first = safe.charAt(0);
            if (first == '=' || first == '+' || first == '@' || first == '\t' || first == '\r'
                    || (first == '-' && (safe.length() == 1 || !Character.isDigit(safe.charAt(1))))) {
                safe = "'" + safe;
            }
        }
        boolean needsQuotes = safe.contains(",") || safe.contains("\"") || safe.contains("\n") || safe.contains("\r");
        if (!needsQuotes) return safe;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }
}
