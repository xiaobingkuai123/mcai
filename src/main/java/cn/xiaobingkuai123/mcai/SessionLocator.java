package cn.xiaobingkuai123.mcai;

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

/** Command-only address. Resolve once, then retain the stable database ID. */
record SessionLocator(boolean internalId, long number, int nextArgument) {
    static SessionLocator parse(String[] args, int start, boolean rename) {
        if (start >= args.length) throw new IllegalArgumentException("Missing session address");
        boolean internal = "--id".equals(args[start]);
        int numberIndex = start + (internal ? 1 : 0);
        if (numberIndex >= args.length) throw new IllegalArgumentException("Missing session number");
        String value = args[numberIndex];
        if (!internal && value.startsWith("#")) value = value.substring(1);
        long number = positive(value);
        int next = numberIndex + 1;
        if (number < 1 || (!internal && number > Integer.MAX_VALUE)
                || (rename ? next >= args.length : next != args.length)
                || Arrays.stream(args, next, args.length).anyMatch("--id"::equals))
            throw new IllegalArgumentException("Invalid session address");
        return new SessionLocator(internal, number, next);
    }

    static long positive(String value) {
        if (value == null || value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) return -1;
        try { long number = Long.parseLong(value); return number > 0 ? number : -1; }
        catch (NumberFormatException invalid) { return -1; }
    }

    CompletableFuture<ConversationRef> resolve(ConversationRepository repository, ConversationOwner owner) {
        return internalId ? repository.getConversation(owner, number)
                : repository.getConversationByHistoryNo(owner, (int) number);
    }
}
