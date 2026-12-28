package com.shop.returns.api.async;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.LoggerFactory;

/**
 * Guarda en memoria lo que se registra con un logger (Logback, sin Spring). Se abre al empezar el
 * test y se cierra al acabar, así no se queda enganchado a otros tests.
 */
final class LogCapture implements AutoCloseable {

    private final Logger logger;
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    LogCapture(Class<?> loggerClass) {
        logger = (Logger) LoggerFactory.getLogger(loggerClass);
        appender.start();
        logger.addAppender(appender);
    }

    List<ILoggingEvent> events() {
        return List.copyOf(appender.list);
    }

    List<ILoggingEvent> at(Level level) {
        return events().stream().filter(event -> event.getLevel() == level).toList();
    }

    /** Todo el texto de un evento: el mensaje y, si lleva error, las clases y mensajes de toda la cadena. */
    static String fullText(ILoggingEvent event) {
        StringBuilder text = new StringBuilder(event.getFormattedMessage());
        List<IThrowableProxy> seen = new ArrayList<>();
        for (IThrowableProxy proxy = event.getThrowableProxy(); proxy != null && !seen.contains(proxy);
                proxy = proxy.getCause()) {
            seen.add(proxy);
            text.append('\n').append(proxy.getClassName()).append(": ").append(proxy.getMessage());
        }
        return text.toString();
    }

    @Override
    public void close() {
        logger.detachAppender(appender);
        appender.stop();
    }
}
