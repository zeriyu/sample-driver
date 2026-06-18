(ns metabase.driver.sqlanywhere
  "Metabase driver for SAP SQL Anywhere 17.

  SQL Anywhere is largely Transact-SQL compatible, so much of the date/time handling mirrors what the SQL Server
  driver does (DATEADD / DATEDIFF / DATEPART). Connections are made through the iAnywhere JDBC 4 driver
  (`sajdbc4.jar`, driver class `sap.jdbc4.sqlanywhere.IDriver`), which ships with the SQL Anywhere client and is
  *not* available on Maven Central — see the README for how to make it available on the classpath."
  (:require [clojure.string :as str]
            [honeysql.core :as hsql]
            [java-time :as t]
            [metabase.driver :as driver]
            [metabase.driver.common :as driver.common]
            [metabase.driver.sql-jdbc.common :as sql-jdbc.common]
            [metabase.driver.sql-jdbc.connection :as sql-jdbc.conn]
            [metabase.driver.sql-jdbc.execute :as sql-jdbc.execute]
            [metabase.driver.sql-jdbc.sync :as sql-jdbc.sync]
            [metabase.driver.sql.query-processor :as sql.qp]
            [metabase.driver.sql.util.unprepare :as unprepare]
            [metabase.util :as u]
            [metabase.util.date-2 :as u.date]
            [metabase.util.honeysql-extensions :as hx]
            [metabase.util.i18n :refer [trs]])
  (:import [java.sql ResultSet ResultSetMetaData Types]
           [java.time LocalDateTime OffsetDateTime OffsetTime]
           [java.util Date]))

(driver/register! :sqlanywhere, :parent :sql-jdbc)

;;; +----------------------------------------------------------------------------------------------------------------+
;;; |                                             metabase.driver impls                                              |
;;; +----------------------------------------------------------------------------------------------------------------+

;; SQL Anywhere's DATEPART(weekday, ...) treats Sunday as the first day of the week by default
;; (connection option `first_day_of_week` defaults to 7). Metabase will apply the user's start-of-week
;; setting on top of this via `adjust-start-of-week` / `adjust-day-of-week`.
(defmethod driver/db-start-of-week :sqlanywhere
  [_]
  :sunday)

;; SQL Anywhere session time zone handling is done through the `time_zone_adjustment` option (in minutes), which
;; doesn't map cleanly onto the report-timezone machinery, so we don't advertise :set-timezone support.
(defmethod driver/supports? [:sqlanywhere :set-timezone]
  [_ _]
  false)

;; SQL Anywhere has no PERCENTILE_CONT / PERCENTILE_DISC aggregate, so disable percentile/median aggregations.
(defmethod driver/supports? [:sqlanywhere :percentile-aggregations]
  [_ _]
  false)

;; REGEXP_SUBSTR is available, so regex extraction works.
(defmethod driver/supports? [:sqlanywhere :regex]
  [_ _]
  true)

(defmethod driver/humanize-connection-error-message :sqlanywhere
  [_ message]
  (condp re-find (str message)
    #"(?i)database server not found"
    (driver.common/connection-error-messages :cannot-connect-check-host-and-port)

    #"(?i)connection.*refused"
    (driver.common/connection-error-messages :cannot-connect-check-host-and-port)

    #"(?i)invalid user ID or password"
    (driver.common/connection-error-messages :password-incorrect)

    #"(?i)database .* was not found"
    (driver.common/connection-error-messages :database-name-incorrect)

    #".*"
    message))

(defmethod driver/connection-properties :sqlanywhere
  [_]
  (->>
   [driver.common/default-host-details
    (assoc driver.common/default-port-details :placeholder 2638)
    (assoc driver.common/default-dbname-details
           :name        "db"
           :placeholder (trs "The database name (DBN)"))
    {:name         "server-name"
     :display-name (trs "Server name")
     :placeholder  (trs "The SQL Anywhere server/engine name (optional)")
     :required     false}
    driver.common/default-user-details
    driver.common/default-password-details
    driver.common/cloud-ip-address-info
    driver.common/ssh-tunnel-preferences
    driver.common/advanced-options-start
    (assoc driver.common/additional-options
           :placeholder "Encryption=TLS(trusted_certificates=...)")
    driver.common/default-advanced-options]
   (map u/one-or-many)
   (apply concat)))

;;; +----------------------------------------------------------------------------------------------------------------+
;;; |                                           metabase.driver.sql impls                                            |
;;; +----------------------------------------------------------------------------------------------------------------+

(defn- date-part
  "A SQL Anywhere date part (`year`, `month`, `dd`, `weekday`, ...) as a raw, un-parameterized SQL fragment so it is
  emitted verbatim rather than as a bound `?` parameter."
  [unit]
  (hsql/raw (name unit)))

(defn- datepart  [unit expr]      (hsql/call :datepart (date-part unit) expr))
(defn- dateadd   [unit amount e]  (hsql/call :dateadd  (date-part unit) amount e))
(defn- datediff  [unit x y]       (hsql/call :datediff (date-part unit) x y))

(def ^:private epoch (hx/literal "1900-01-01"))

(defn- date-trunc
  "Truncate `expr` to `unit` using the Transact-SQL `DATEADD`/`DATEDIFF` idiom, anchoring at 1900-01-01 (a Monday)."
  [unit expr]
  (dateadd unit (datediff unit epoch expr) epoch))

(defmethod sql.qp/current-datetime-honeysql-form :sqlanywhere
  [_]
  (hsql/raw "CURRENT TIMESTAMP"))

(defmethod sql.qp/add-interval-honeysql-form :sqlanywhere
  [_ hsql-form amount unit]
  (dateadd unit amount hsql-form))

(defmethod sql.qp/unix-timestamp->honeysql [:sqlanywhere :seconds]
  [_ _ expr]
  (dateadd :second expr (hx/literal "1970-01-01 00:00:00")))

(defmethod sql.qp/unix-timestamp->honeysql [:sqlanywhere :milliseconds]
  [driver _ expr]
  ;; DATEDIFF/DATEADD work on a 32-bit integer count, so adding milliseconds directly would overflow. Convert to
  ;; seconds first and let the :seconds impl do the work.
  (sql.qp/unix-timestamp->honeysql driver :seconds (hsql/call :/ expr 1000)))

(defmethod sql.qp/date [:sqlanywhere :default]         [_ _ expr] expr)
(defmethod sql.qp/date [:sqlanywhere :minute]          [_ _ expr] (date-trunc :minute expr))
(defmethod sql.qp/date [:sqlanywhere :minute-of-hour]  [_ _ expr] (datepart :minute expr))
(defmethod sql.qp/date [:sqlanywhere :hour]            [_ _ expr] (date-trunc :hour expr))
(defmethod sql.qp/date [:sqlanywhere :hour-of-day]     [_ _ expr] (datepart :hour expr))
(defmethod sql.qp/date [:sqlanywhere :day]             [_ _ expr] (hx/->date expr))
(defmethod sql.qp/date [:sqlanywhere :day-of-month]    [_ _ expr] (datepart :day expr))
(defmethod sql.qp/date [:sqlanywhere :day-of-year]     [_ _ expr] (datepart :dayofyear expr))
(defmethod sql.qp/date [:sqlanywhere :month]           [_ _ expr] (date-trunc :month expr))
(defmethod sql.qp/date [:sqlanywhere :month-of-year]   [_ _ expr] (datepart :month expr))
(defmethod sql.qp/date [:sqlanywhere :quarter]         [_ _ expr] (date-trunc :quarter expr))
(defmethod sql.qp/date [:sqlanywhere :quarter-of-year] [_ _ expr] (datepart :quarter expr))
(defmethod sql.qp/date [:sqlanywhere :year]            [_ _ expr] (date-trunc :year expr))
(defmethod sql.qp/date [:sqlanywhere :year-of-era]     [_ _ expr] (datepart :year expr))
(defmethod sql.qp/date [:sqlanywhere :week-of-year]    [_ _ expr] (datepart :week expr))

(defmethod sql.qp/date [:sqlanywhere :day-of-week]
  [_ _ expr]
  (sql.qp/adjust-day-of-week :sqlanywhere (datepart :weekday expr)))

(defmethod sql.qp/date [:sqlanywhere :week]
  [_ _ expr]
  (sql.qp/adjust-start-of-week :sqlanywhere (partial date-trunc :week) expr))

(defmethod sql.qp/->honeysql [:sqlanywhere :regex-match-first]
  [driver [_ arg pattern]]
  (hsql/call :regexp_substr (sql.qp/->honeysql driver arg) pattern))

(defmethod sql.qp/->honeysql [:sqlanywhere :median]
  [driver [_ arg]]
  ;; no PERCENTILE_CONT, so approximate median with MEDIAN() which SQL Anywhere does provide as an aggregate
  (hsql/call :median (sql.qp/->honeysql driver arg)))

(defmethod unprepare/unprepare-value [:sqlanywhere Date]
  [_ value]
  (format "CAST('%s' AS TIMESTAMP)" (u.date/format value)))

;;; +----------------------------------------------------------------------------------------------------------------+
;;; |                                         metabase.driver.sql-jdbc impls                                         |
;;; +----------------------------------------------------------------------------------------------------------------+

(def ^:private database-type->base-type
  "Map of (lower-cased) SQL Anywhere column type -> Metabase base type."
  {:bigint                          :type/BigInteger
   :binary                          :type/*
   :bit                             :type/Boolean
   :char                            :type/Text
   :character                       :type/Text
   :date                            :type/Date
   :datetime                        :type/DateTime
   :datetimeoffset                  :type/DateTimeWithLocalTZ
   :decimal                         :type/Decimal
   :double                          :type/Float
   :float                           :type/Float
   :image                           :type/*
   :int                             :type/Integer
   :integer                         :type/Integer
   :long                            :type/Text
   :money                           :type/Decimal
   :nchar                           :type/Text
   :ntext                           :type/Text
   :numeric                         :type/Decimal
   :nvarchar                        :type/Text
   :real                            :type/Float
   :smalldatetime                   :type/DateTime
   :smallint                        :type/Integer
   :smallmoney                      :type/Decimal
   :text                            :type/Text
   :time                            :type/Time
   :timestamp                       :type/DateTime
   :tinyint                         :type/Integer
   :uniqueidentifier                :type/UUID
   :uniqueidentifierstr             :type/Text
   :varbinary                       :type/*
   :varchar                         :type/Text
   :xml                             :type/Structured
   (keyword "char varying")              :type/Text
   (keyword "character varying")         :type/Text
   (keyword "double precision")          :type/Float
   (keyword "long binary")               :type/*
   (keyword "long nvarchar")             :type/Text
   (keyword "long varchar")              :type/Text
   (keyword "unsigned bigint")           :type/BigInteger
   (keyword "unsigned int")              :type/Integer
   (keyword "unsigned integer")          :type/Integer
   (keyword "unsigned smallint")         :type/Integer
   (keyword "unsigned tinyint")          :type/Integer
   (keyword "timestamp with time zone")  :type/DateTimeWithLocalTZ})

(defmethod sql-jdbc.sync/database-type->base-type :sqlanywhere
  [_ column]
  (database-type->base-type
   (keyword (str/lower-case (name column)))))

;; Don't sync SQL Anywhere's internal/system schemas.
(defmethod sql-jdbc.sync/excluded-schemas :sqlanywhere
  [_]
  #{"SYS" "SA_DEBUG" "dbo" "rs_systabgroup" "diagnostics" "SA_DIAGNOSTICS"})

(defmethod sql-jdbc.conn/connection-details->spec :sqlanywhere
  [_ {:keys [host port db dbname server-name user password]
      :or   {host "localhost", port 2638}
      :as   details}]
  (let [dbn  (or (not-empty db) (not-empty dbname))
        port (if (string? port) (Integer/parseInt port) port)
        ;; The iAnywhere JDBC URL takes the form
        ;;   jdbc:sqlanywhere:Host=host:port;Server=eng;DBN=db;UID=user;PWD=pass
        subname (str "Host=" host ":" port
                     (when (not-empty server-name) (str ";Server=" server-name))
                     (when dbn                      (str ";DBN=" dbn))
                     (when (not-empty user)         (str ";UID=" user))
                     (when (not-empty password)     (str ";PWD=" password)))]
    (-> {:classname   "sap.jdbc4.sqlanywhere.IDriver"
         :subprotocol "sqlanywhere"
         :subname     subname}
        (sql-jdbc.common/handle-additional-options details, :seperator-style :semicolon))))

;; SQL Anywhere returns DATE columns as java.sql.Date / TIME as java.sql.Time; read them as the corresponding
;; java.time types so the query processor gets consistent values.
(defmethod sql-jdbc.execute/read-column-thunk [:sqlanywhere Types/DATE]
  [_ ^ResultSet rs _ ^Integer i]
  (fn []
    (when-let [d (.getDate rs i)]
      (.toLocalDate d))))

(defmethod sql-jdbc.execute/read-column-thunk [:sqlanywhere Types/TIME]
  [_ ^ResultSet rs _ ^Integer i]
  (fn []
    (when-let [t (.getTime rs i)]
      (.toLocalTime t))))

(defmethod sql-jdbc.execute/read-column-thunk [:sqlanywhere Types/TIMESTAMP]
  [_ ^ResultSet rs ^ResultSetMetaData rsmeta ^Integer i]
  (let [^Class klass (if (str/includes? (str/lower-case (.getColumnTypeName rsmeta i)) "time zone")
                        OffsetDateTime
                        LocalDateTime)]
    (fn []
      (.getObject rs i klass))))

;; SQL Anywhere has no native OffsetTime; store it as a LocalTime at UTC.
(defmethod sql-jdbc.execute/set-parameter [:sqlanywhere OffsetTime]
  [driver prepared-statement i t]
  (let [local-time (t/local-time (t/with-offset-same-instant t (t/zone-offset 0)))]
    (sql-jdbc.execute/set-parameter driver prepared-statement i local-time)))
