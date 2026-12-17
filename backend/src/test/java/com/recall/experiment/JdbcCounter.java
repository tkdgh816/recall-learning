package com.recall.experiment;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.jdbc.datasource.DelegatingDataSource;

class JdbcCounter implements BeanPostProcessor {
    static final ThreadLocal<JdbcCounter> CURRENT = new ThreadLocal<>();
    int reads, writes, batches, adds;
    Runnable beforeReviewWrite;

    @Override
    public Object postProcessAfterInitialization(Object bean, String name) {
        if (!(bean instanceof DataSource ds) || !name.equals("dataSource")) return bean;
        return new DelegatingDataSource(ds) {
            @Override
            public Connection getConnection() throws java.sql.SQLException {
                var con = super.getConnection();
                return CURRENT.get() == null ? con : instrument(Connection.class, con, "");
            }
        };
    }

    private static <T> T instrument(Class<T> type, T target, String sql) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            try {
                var active = CURRENT.get();
                if (active != null && active.beforeReviewWrite != null
                        && method.getName().startsWith("execute") && sql.contains("update review_state")) {
                    var action = active.beforeReviewWrite;
                    active.beforeReviewWrite = null;
                    action.run();
                }
                var result = method.invoke(target, args);
                var tally = CURRENT.get();
                if (tally == null) return result;
                switch (method.getName()) {
                    case "prepareStatement" -> {
                        return instrument(PreparedStatement.class, (PreparedStatement) result, (String) args[0]);
                    }
                    case "executeQuery" -> tally.reads++;
                    case "executeUpdate", "executeLargeUpdate" -> tally.writes++;
                    case "execute" -> {
                        if (sql.stripLeading().startsWith("select")) tally.reads++;
                        else tally.writes++;
                    }
                    case "addBatch" -> tally.adds++;
                    case "executeBatch", "executeLargeBatch" -> tally.batches++;
                }
                return result;
            } catch (InvocationTargetException error) {
                throw error.getCause();
            }
        }));
    }
}
