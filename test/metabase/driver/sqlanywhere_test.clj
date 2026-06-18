(ns metabase.driver.sqlanywhere-test
  "Tests for the SQL Anywhere driver.

  The connection-spec / type-mapping tests here are pure and run without a live database. The remaining tests use
  `mt/test-driver`, which is a no-op unless `:sqlanywhere` is in the `DRIVERS` env var and a reachable SQL Anywhere
  17 instance has been configured via the `MB_SQLANYWHERE_TEST_*` environment variables."
  (:require [clojure.test :refer :all]
            [metabase.driver.sql-jdbc.connection :as sql-jdbc.conn]
            [metabase.driver.sql-jdbc.sync :as sql-jdbc.sync]))

(deftest connection-details->spec-test
  (testing "basic connection details produce the expected iAnywhere JDBC URL"
    (is (= {:classname   "sap.jdbc4.sqlanywhere.IDriver"
            :subprotocol "sqlanywhere"
            :subname     "Host=localhost:2638;DBN=demo;UID=DBA;PWD=sql"}
           (sql-jdbc.conn/connection-details->spec :sqlanywhere
             {:host     "localhost"
              :port     2638
              :db       "demo"
              :user     "DBA"
              :password "sql"}))))

  (testing "a string port is parsed, and the optional server name is included"
    (is (= {:classname   "sap.jdbc4.sqlanywhere.IDriver"
            :subprotocol "sqlanywhere"
            :subname     "Host=db.example.com:2639;Server=myeng17;DBN=demo;UID=DBA;PWD=sql"}
           (sql-jdbc.conn/connection-details->spec :sqlanywhere
             {:host        "db.example.com"
              :port        "2639"
              :db          "demo"
              :server-name "myeng17"
              :user        "DBA"
              :password    "sql"}))))

  (testing "additional options are appended with a semicolon separator"
    (is (= {:classname   "sap.jdbc4.sqlanywhere.IDriver"
            :subprotocol "sqlanywhere"
            :subname     "Host=localhost:2638;DBN=demo;UID=DBA;PWD=sql;Encryption=TLS"}
           (sql-jdbc.conn/connection-details->spec :sqlanywhere
             {:host               "localhost"
              :port               2638
              :db                 "demo"
              :user               "DBA"
              :password           "sql"
              :additional-options "Encryption=TLS"})))))

(deftest database-type->base-type-test
  (testing "SQL Anywhere column types map onto the expected Metabase base types"
    (are [col expected] (= expected (sql-jdbc.sync/database-type->base-type :sqlanywhere col))
      :bigint                            :type/BigInteger
      :int                               :type/Integer
      :integer                           :type/Integer
      :smallint                          :type/Integer
      :tinyint                           :type/Integer
      :bit                               :type/Boolean
      :decimal                           :type/Decimal
      :numeric                           :type/Decimal
      :money                             :type/Decimal
      :double                            :type/Float
      :real                              :type/Float
      :varchar                           :type/Text
      :nvarchar                          :type/Text
      (keyword "long varchar")           :type/Text
      :date                              :type/Date
      :time                              :type/Time
      :timestamp                         :type/DateTime
      (keyword "timestamp with time zone") :type/DateTimeWithLocalTZ
      :uniqueidentifier                  :type/UUID
      ;; type matching should be case-insensitive
      :VARCHAR                           :type/Text
      :BigInt                            :type/BigInteger)))
