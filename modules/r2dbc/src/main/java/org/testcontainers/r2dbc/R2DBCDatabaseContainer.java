package org.testcontainers.r2dbc;

import io.r2dbc.spi.ConnectionFactoryOptions;
import org.testcontainers.lifecycle.Startable;

public interface R2DBCDatabaseContainer extends Startable {
    ConnectionFactoryOptions configure(ConnectionFactoryOptions options);

    /**
     * @return an R2DBC connection URL that may be used to connect to the dockerized database
     */
    default String getR2dbcUrl() {
        throw new UnsupportedOperationException("getR2dbcUrl not implemented for this container");
    }
}
