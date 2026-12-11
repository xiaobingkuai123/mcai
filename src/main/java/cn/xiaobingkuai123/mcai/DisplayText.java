package cn.xiaobingkuai123.mcai;

import java.util.ArrayList;
import java.util.List;

final class DisplayText {
    private DisplayText() {}

    static List<String> chunks(String text, int limit) {
        if (limit < 1) throw new IllegalArgumentException("Text chunk size must be positive");
        List<String> result = new ArrayList<>();
        for (int start = 0; start < text.length();) {
            int end = start;
            for (int count = 0; count < limit && end < text.length(); count++) {
                end += Character.charCount(text.codePointAt(end));
            }
            result.add(text.substring(start, end));
            start = end;
        }
        return List.copyOf(result);
    }

    static List<String> lines(String text, int limit) {
        List<String> result = new ArrayList<>();
        for (String line : normalize(text).split("\n", -1)) {
            if (line.isEmpty()) result.add("");
            else result.addAll(chunks(line, limit));
        }
        return List.copyOf(result);
    }

    static List<String> bookPages(String text) {
        // Leave room for wide glyphs and use fewer rows than a vanilla book can display.
        List<String> lines = lines(text, 16);
        List<String> pages = new ArrayList<>();
        for (int i = 0; i < lines.size(); i += 12) {
            pages.add(String.join("\n", lines.subList(i, Math.min(i + 12, lines.size()))));
        }
        return List.copyOf(pages);
    }

    static String normalize(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }
}
