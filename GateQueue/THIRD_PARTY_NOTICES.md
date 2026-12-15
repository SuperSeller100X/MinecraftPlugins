# Third-party notices

## LimboAPI public API (compile-time only)

GateQueue vendors the public API source files needed to compile against
[LimboAPI 1.2.0](https://github.com/Elytrium/LimboAPI/tree/1.2.0/api/src/main/java),
commit `cd34c9c3b2951f040c840de00dd9215b37138655`. The 35 files are the dependency
closure of the API types used by GateQueue; standalone utilities not referenced by
those types are omitted. The source is unchanged apart from normalizing one trailing
blank line in `Dimension.java`. The files live under `src/main/java/net/elytrium/limboapi/api`
and are excluded from the GateQueue JAR. The upstream LimboAPI plugin must still be
installed separately at runtime; see the README for the compatible 1.2.0 dev-build
required on Velocity 4.4.0. The vendored compile-time API remains from the stable tag.

The API is licensed under the MIT License; see
[`src/main/java/net/elytrium/limboapi/api/LICENSE`](src/main/java/net/elytrium/limboapi/api/LICENSE).
The `mcprotocollib/NibbleArray3D.java` file retains its separate MIT notice for
Steveice10 (Copyright 2013-2021).
