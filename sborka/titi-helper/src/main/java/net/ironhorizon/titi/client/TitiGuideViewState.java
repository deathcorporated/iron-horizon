package net.ironhorizon.titi.client;

import net.ironhorizon.titi.TitiGuide;
import net.ironhorizon.titi.network.TitiGuideReplyPayload;
import net.ironhorizon.titi.network.TitiGuideTopic;

/** Main client thread only. It never writes to the world or sends a packet. */
final class TitiGuideViewState {
    enum Source {
        BOOK("book"), PENDING("pending"), LIVE("live"), UNAVAILABLE("unavailable");

        final String key;
        Source(String key) {
            this.key = key;
        }
    }

    private TitiGuideTopic topic;
    private TitiGuide.Hint book;
    private TitiGuide.Hint live;
    private Source source = Source.BOOK;
    private int generation;
    private boolean learnedBook;

    void select(TitiGuideTopic nextTopic, TitiGuide.Hint instantBook) {
        topic = nextTopic;
        book = instantBook;
        live = null;
        source = Source.BOOK;
        generation = 0;
        learnedBook = false;
    }

    void begin(int id, boolean askLive) {
        generation = id;
        learnedBook = false;
        live = null;
        source = askLive ? Source.PENDING : Source.BOOK;
    }

    boolean accept(TitiGuideReplyPayload reply) {
        if (generation == 0 || reply.generation() != generation || reply.topic() != topic) {
            return false;
        }
        switch (reply.mode()) {
            case BOOK -> {
                if (learnedBook || reply.body().isEmpty()) {
                    return false;
                }
                learnedBook = true;
                book = new TitiGuide.Hint(reply.title(), reply.body());
                return source != Source.LIVE;
            }
            case LIVE -> {
                if (source != Source.PENDING) {
                    return false;
                }
                if (reply.body().isEmpty()) {
                    source = Source.UNAVAILABLE;
                } else {
                    live = new TitiGuide.Hint(reply.title(), reply.body());
                    source = Source.LIVE;
                }
            }
            case UNAVAILABLE -> {
                if (source != Source.PENDING) {
                    return false;
                }
                source = Source.UNAVAILABLE;
            }
        }
        return true;
    }

    boolean timeout() {
        if (source != Source.PENDING) {
            return false;
        }
        source = Source.UNAVAILABLE;
        return true;
    }

    int close() {
        int id = generation;
        generation = 0;
        live = null;
        source = Source.BOOK;
        return id;
    }

    TitiGuide.Hint displayed() {
        return source == Source.LIVE ? live : book;
    }

    Source source() {
        return source;
    }
}
