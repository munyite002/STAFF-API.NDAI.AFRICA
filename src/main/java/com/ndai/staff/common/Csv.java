package com.ndai.staff.common;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** CSV for exports: UTF-8 with a BOM (Excel opens it correctly), every field quoted, formula-safe (RV-33). */
public final class Csv {

    private Csv() {
    }

    public static byte[] write(List<String> headers, List<List<Object>> rows) {
        StringBuilder sb = new StringBuilder("﻿");
        line(sb, headers.stream().map(h -> (Object) h).toList());
        rows.forEach(r -> line(sb, r));
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Text starting with = + - @ tab or return would run as a formula in Excel: prefix it with a quote. */
    public static String safe(String value) {
        if (value == null || value.isEmpty()) return value;
        char c = value.charAt(0);
        return c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r' ? "'" + value : value;
    }

    private static void line(StringBuilder sb, List<Object> fields) {
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) sb.append(',');
            Object f = fields.get(i);
            String s = f == null ? "" : f instanceof Number ? f.toString() : safe(f.toString());
            sb.append('"').append(s.replace("\"", "\"\"")).append('"');
        }
        sb.append("\r\n");
    }
}
