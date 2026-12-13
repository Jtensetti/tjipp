# Tredjepartskomponenter

| Komponent | Låsning | Licens |
|---|---|---|
| [NFCPassportReader](https://github.com/AndyQ/NFCPassportReader) | `6e37f1ab249fef82771da46d32707f2b94ed090f` | [MIT](PassportCapture/NFCPassportReader-LICENSE.txt), Andy Qua |
| [OpenSSL-Package](https://github.com/krzyzanowskim/OpenSSL-Package) | `4ac3f9a68731cb3cf736a591814bad9a7a2008c8`, 3.6.5000 | [Apache-2.0](licenses/Apache-2.0.txt) |

Swift Package Manager hämtar beroendena. Paketens licenser och attribution ska
följa med vid distribution. Apples systemramverk och Xcode följer Apples villkor.
CI-actions är låsta till fullständiga revisioner i workflowfilen.

Androids JVM-tester använder [JUnit 4.13.2](https://github.com/junit-team/junit4/tree/r4.13.2)
(EPL-1.0) och [Robolectric 4.16.1](https://github.com/robolectric/robolectric/tree/robolectric-4.16.1)
(MIT). De följer inte med i appen.

Det separata Androidlabbet har [egna passbibliotek](android/lab/PASSPORT.md).
JVM-testerna använder också [JSON-java 20250517](https://github.com/stleary/JSON-java/tree/20250517)
under projektets licens. I appen används Androids inbyggda JSON-klasser.
