package com.upc.computer.modules.observability;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.async.AsyncQueueFullPolicy;
import org.apache.logging.log4j.core.async.EventRoute;

/**
 * Only the terminal uses an async queue. The rolling file already has the event.
 * Log4j's built-in discard policy prints a warning to stderr on overflow, which
 * can block on the same paused terminal as stdout.
 */
public final class ConsoleQueueFullPolicy implements AsyncQueueFullPolicy {
    @Override
    public EventRoute getRoute(long backgroundThreadId, Level level) {
        return EventRoute.DISCARD;
    }
}
