package org.dr.service.export;

import java.util.List;
import java.util.Map;

/**
 * Strategy interface for exporting database table rows into a downloadable format (SRP / OCP).
 */
public interface TableExportStrategy {

    String format();

    String fileExtension();

    String contentType();

    byte[] export(String tableName, List<String> columnNames, List<Map<String, Object>> rows);
}
