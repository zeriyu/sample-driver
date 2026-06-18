# `lib/`

Place the proprietary SQL Anywhere JDBC driver here:

```
lib/sajdbc4.jar
```

It ships with the SQL Anywhere 17 install at `$SQLANY17/java/sajdbc4.jar` and is
referenced from `deps.edn` via `:local/root "lib/sajdbc4.jar"`. It is intentionally
**not** committed to this repository (see `.gitignore`) because it is not
redistributable. See the top-level `README.md` for details.
