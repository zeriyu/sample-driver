# Metabase SQL Anywhere Driver

A community [Metabase](https://www.metabase.com) driver for **SAP SQL Anywhere 17**.

It is a `:sql-jdbc`-based driver that connects through the iAnywhere JDBC 4 driver
(`sajdbc4.jar`) and translates Metabase queries into SQL Anywhere's (largely
Transact-SQL compatible) dialect.

> **Note**: this is a 3rd-party driver and is not officially supported by SAP or Metabase.

## The JDBC driver (`sajdbc4.jar`)

SQL Anywhere's JDBC driver is **proprietary** and is **not** published to Maven
Central. It ships with the SQL Anywhere 17 client/server installation. After
installing SQL Anywhere you will find it at:

```
$SQLANY17/java/sajdbc4.jar
```

Copy it into this project's `lib/` directory so the build and tests can find it:

```
mkdir -p lib
cp "$SQLANY17/java/sajdbc4.jar" lib/sajdbc4.jar
```

(Alternatively, edit the `:local/root` path in `deps.edn` to point at wherever the
jar lives on your machine.)

The native client library that `sajdbc4.jar` depends on (`dbjdbc17`) must also be
available at runtime via the OS library path (`LD_LIBRARY_PATH` on Linux,
`DYLD_LIBRARY_PATH` on macOS, `PATH` on Windows) — this is usually handled by
sourcing the SQL Anywhere environment script (e.g. `source $SQLANY17/bin64/sa_config.sh`).

## Building

The driver is built the same way as Metabase's other community drivers (see the
[sample Sudoku driver build instructions](https://github.com/metabase/sudoku-driver)).
Point the `:build` alias in `deps.edn` at your local Metabase checkout, then run:

```
clojure -X:build
```

The resulting `sqlanywhere.metabase-driver.jar` will be written to `./target`.
Drop it into your Metabase instance's `plugins/` directory and restart Metabase.

## Connecting

When adding a SQL Anywhere database in Metabase you can configure:

| Field             | JDBC parameter | Notes                                                            |
|-------------------|----------------|------------------------------------------------------------------|
| Host              | `Host`         | hostname or IP of the database server                            |
| Port              | `Host` (`:port`) | defaults to `2638`                                             |
| Database name     | `DBN`          | the running database name on the server                          |
| Server name       | `Server`       | optional — the SQL Anywhere engine/server name                   |
| Username          | `UID`          |                                                                  |
| Password          | `PWD`          |                                                                  |
| Additional options| —              | appended to the connection string, e.g. `Encryption=TLS(...)`    |

These map onto a JDBC URL of the form:

```
jdbc:sqlanywhere:Host=host:port;Server=eng;DBN=db;UID=user;PWD=pass
```

## Feature notes

* **Date/time** functions are implemented with `DATEADD` / `DATEDIFF` / `DATEPART`.
* **Regex extraction** (`regex-match-first`) uses `REGEXP_SUBSTR`.
* **Set timezone** is not advertised — SQL Anywhere uses the `time_zone_adjustment`
  option, which doesn't map cleanly onto Metabase's report-timezone mechanism.
* **Percentile / median aggregations** that rely on `PERCENTILE_CONT` are disabled;
  `median` falls back to SQL Anywhere's `MEDIAN()` aggregate.

## Testing

### Set up

To run the Metabase core test suite against this driver you need a reachable SQL
Anywhere 17 instance and a `:user/sqlanywhere` alias in your personal
`~/.clojure/deps.edn`:

```clojure
{:aliases
 {:user/sqlanywhere {:extra-paths ["/path/to/sqlanywhere-driver/test"]
                     :extra-deps  {metabase/sqlanywhere-driver {:local/root "/path/to/sqlanywhere-driver"}}}}}
```

Configure the connection via environment variables:

```
export MB_SQLANYWHERE_TEST_HOST=localhost
export MB_SQLANYWHERE_TEST_PORT=2638
export MB_SQLANYWHERE_TEST_SERVER=myeng17   # optional
export MB_SQLANYWHERE_TEST_DB=metabase_test
export MB_SQLANYWHERE_TEST_USER=DBA
export MB_SQLANYWHERE_TEST_PASSWORD=sql
export DRIVERS=sqlanywhere
```

### Driver-local unit tests

The connection-spec and type-mapping tests in
`test/metabase/driver/sqlanywhere_test.clj` are pure and do not require a live
database; the remaining `mt/test-driver` tests are skipped unless `:sqlanywhere`
is in `DRIVERS` and the environment variables above are set.
