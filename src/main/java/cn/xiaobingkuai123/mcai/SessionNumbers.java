package cn.xiaobingkuai123.mcai;

final class SessionNumbers {
    private SessionNumbers() {}

    static int parse(String value) {
        if (value == null || value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) return -1;
        try {
            int number = Integer.parseInt(value);
            return number > 0 ? number : -1;
        } catch (NumberFormatException overflow) { return -1; }
    }
}
