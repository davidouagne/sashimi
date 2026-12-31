package fr.aphp.sashimi

import fr.aphp.sashimi.adapter.jooq.SqlTableParser
import org.jboss.logmanager.Logger
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord

/** Runs [action] and returns the messages [source] logged at exactly [level]. */
internal fun logMessages(
    level: Level,
    source: Class<*> = SqlTableParser::class.java,
    action: () -> Unit,
): List<String> {
    val messages = mutableListOf<String>()
    val handler =
        object : Handler() {
            override fun publish(record: LogRecord) {
                if (record.level.intValue() == level.intValue()) messages.add(record.message)
            }

            override fun flush() = Unit

            override fun close() = Unit
        }
    val logger = Logger.getLogger(source.name)
    val previousLevel = logger.level
    logger.addHandler(handler)
    try {
        logger.level = level
        action()
    } finally {
        logger.level = previousLevel
        logger.removeHandler(handler)
    }
    return messages
}
