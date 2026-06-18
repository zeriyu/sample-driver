(ns metabase.test.data.sqlanywhere
  "Test extensions for the SQL Anywhere driver. Includes logic for building connection specs from environment
  variables and mapping Metabase base types onto SQL Anywhere column types so the core Metabase test suite can run
  against a live SQL Anywhere 17 instance."
  (:require [metabase.test.data.interface :as tx]
            [metabase.test.data.sql :as sql.tx]
            [metabase.test.data.sql-jdbc :as sql-jdbc.tx]
            [metabase.test.data.sql-jdbc.load-data :as load-data]))

(sql-jdbc.tx/add-test-extensions! :sqlanywhere)

(defmethod tx/has-questionable-timezone-support? :sqlanywhere [_] true)

(defmethod tx/sorts-nil-first? :sqlanywhere [_ _] false)

;; SQL Anywhere auto-incrementing primary key
(defmethod sql.tx/pk-sql-type :sqlanywhere [_] "INTEGER NOT NULL DEFAULT AUTOINCREMENT")

(doseq [[base-type db-type] {:type/BigInteger     "BIGINT"
                             :type/Boolean        "BIT"
                             :type/Date           "DATE"
                             :type/DateTime       "TIMESTAMP"
                             :type/DateTimeWithTZ "TIMESTAMP WITH TIME ZONE"
                             :type/Decimal        "DECIMAL"
                             :type/Float          "DOUBLE"
                             :type/Integer        "INTEGER"
                             :type/Text           "LONG VARCHAR"
                             :type/Time           "TIME"
                             :type/UUID           "UNIQUEIDENTIFIER"}]
  (defmethod sql.tx/field-base-type->sql-type [:sqlanywhere base-type] [_ _] db-type))

(defmethod tx/dbdef->connection-details :sqlanywhere
  [_ context {:keys [database-name]}]
  (merge
   {:host        (tx/db-test-env-var-or-throw :sqlanywhere :host "localhost")
    :port        (Integer/parseUnsignedInt (tx/db-test-env-var-or-throw :sqlanywhere :port "2638"))
    :server-name (tx/db-test-env-var :sqlanywhere :server)
    :timezone    :America/Los_Angeles}
   (when-let [user (tx/db-test-env-var :sqlanywhere :user)]
     {:user user})
   (when-let [password (tx/db-test-env-var :sqlanywhere :password)]
     {:password password})
   (when (= context :db)
     {:db (or (tx/db-test-env-var :sqlanywhere :db) database-name)})))

;; SQL Anywhere is happiest loading rows one INSERT batch at a time.
(defmethod load-data/load-data! :sqlanywhere [& args]
  (apply load-data/load-data-all-at-once! args))

(defmethod sql.tx/standalone-column-comment-sql :sqlanywhere [& args]
  (apply sql.tx/standard-standalone-column-comment-sql args))

(defmethod sql.tx/standalone-table-comment-sql :sqlanywhere [& args]
  (apply sql.tx/standard-standalone-table-comment-sql args))
