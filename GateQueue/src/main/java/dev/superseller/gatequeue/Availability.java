package dev.superseller.gatequeue;

/** Result of a status ping; never inferred from a Velocity try list. */
final class Availability {
    enum Kind { UNKNOWN, OFFLINE, RESTARTING, FULL, AVAILABLE }

    final Kind kind;
    final int online;
    final int maximum;
    final boolean everOnline;

    private Availability(Kind kind, int online, int maximum, boolean everOnline) {
        this.kind = kind;
        this.online = online;
        this.maximum = maximum;
        this.everOnline = everOnline;
    }

    static Availability unknown() { return new Availability(Kind.UNKNOWN, -1, -1, false); }

    static Availability failed(Availability previous) {
        return new Availability(previous.everOnline ? Kind.RESTARTING : Kind.OFFLINE, -1, -1, previous.everOnline);
    }

    static Availability restart(Availability previous) {
        return new Availability(Kind.RESTARTING, -1, -1, previous.everOnline);
    }

    static Availability success(int online, int maximum, int configuredCapacity, int localConnected) {
        int count = online >= 0 ? Math.max(online, Math.max(0, localConnected)) : (localConnected > 0 ? localConnected : -1);
        if (configuredCapacity > 0 && count < 0) return new Availability(Kind.UNKNOWN, -1, maximum, true);
        int limit = configuredCapacity > 0 ? configuredCapacity : Integer.MAX_VALUE;
        if (maximum >= 0) limit = Math.min(limit, maximum);
        if (limit == 0 || (limit != Integer.MAX_VALUE && count >= 0 && count >= limit)) {
            return new Availability(Kind.FULL, count, maximum, true);
        }
        return new Availability(Kind.AVAILABLE, count, maximum, true);
    }

    boolean isAvailable() { return kind == Kind.AVAILABLE; }

    String messageKey() {
        switch (kind) {
            case FULL: return "server-full";
            case RESTARTING: return "lobby-restarting";
            case OFFLINE: return "lobby-offline";
            case UNKNOWN: return "lobby-offline";
            default: return "connecting";
        }
    }
}
