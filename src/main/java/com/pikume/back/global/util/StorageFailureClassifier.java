package com.pikume.back.global.util;

import org.hibernate.exception.JDBCConnectionException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;

import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;

public final class StorageFailureClassifier {

	private StorageFailureClassifier() {
	}

	public static boolean isKnownStorageFailure(Throwable failure) {
		for (Throwable current = failure; current != null; current = current.getCause()) {
			if (current instanceof DataAccessResourceFailureException
					|| current instanceof TransientDataAccessException
					|| current instanceof RecoverableDataAccessException
					|| current instanceof JDBCConnectionException
					|| current instanceof SQLRecoverableException
					|| current instanceof SQLTransientException
					|| current instanceof SQLException sql && sql.getSQLState() != null
							&& sql.getSQLState().startsWith("08")) return true;
		}
		return false;
	}
}
