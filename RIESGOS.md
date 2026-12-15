# Riesgos tecnicos

Separé lo que ya mitigó el código de lo que todavía necesita operación o una
validación de producción. La probabilidad es cualitativa para este contexto,
no una frecuencia calculada. Considero crítico cualquier riesgo que pueda
duplicar dinero, perderlo o exponer información de un cliente.

| Riesgo | Probabilidad | Impacto | Mitigacion implementada / accion pendiente |
|---|---|---|---|
| Timeout despues de que RCI procesa | Alta: p99 8 s en franjas pico | Critico: duplicacion o perdida de dinero | Referencia persistida e inmutable; consultar antes de enviar; 409 obliga a reconciliar; no revertir por timeout. |
| RCI 503 y mantenimiento dominical | Alta | Alto: atrasos | Cola durable en transfers; backoff exponencial con jitter; pausa domingo 00–02 Bogota; conservar EN_PROCESO. |
| Reinicio entre debito y envio | Media | Critico | Debito, movimientos y fila pendiente en una transaccion; worker recupera filas tras reinicio. |
| Reinicio despues de aceptacion externa | Media | Critico | GET de referencia detecta aceptacion; finalizacion local atomica e idempotente. |
| Rechazo externo o worker concurrente | Media | Critico: doble reversion | Bloqueo de cuentas del cliente en orden consistente; recargar estado; revertir solo EN_PROCESO dentro de la transaccion. |
| Limite diario o saldo bajo concurrencia | Alta | Critico | Bloqueos transaccionales sobre todas las cuentas del documento; GMF incluido en disponible; EN_PROCESO consume cupo. Pruebas H2 verifican saldo, claves simultáneas y límite agregado entre cuentas, incluido el valor exacto permitido. Revalidar en el motor productivo. |
| RCI no resoluble durante dias | Media | Critico | Reintentos automaticos limitados a siete dias, muy por debajo de unicidad de 90 dias. No reenviar ni devolver dinero sin conciliacion manual. Pendiente alerta operativa y procedimiento bancario. |
| Restaurar backup que reutilice secuencia | Baja | Critico | Conservar secuencia y referencias; reconciliar antes de reabrir escrituras. No reiniciar secuencias ni eliminar transferencias en produccion. |
| Compromiso del gateway / header falsificado | Media | Critico | API ligada a loopback local. En produccion: red privada, mTLS gateway-servicio y eliminacion de headers enviados por usuarios antes de fijar identidad. |
| Exposicion de secretos o datos sensibles | Media | Critico | Certificados y claves fuera de Git en .local, ACL local restringida, credenciales por entorno; mascaras de cuenta y logs sanitizados. Cifrado de volumen/backup y gestor de secretos pendientes para produccion. |
| Certificados locales vencidos | Alta tras 30 dias | Medio | TLS falla cerrado. Generar material nuevo en un directorio separado y actualizar variables; no usar trust-all ni desactivar hostname verification. |
| Paginacion profunda satura DB | Alta sin prevencion | Alto | Cursor, indice compuesto, ventanas temporales, paginas acotadas, limites por cliente. Medidos 2 M locales: p95 45,92 ms y scanCount 201. Pendientes trafico mixto y tabla global grande. |
| H2 no representa el motor bancario | Alta | Alto | Uso exclusivamente local; una instancia por archivo. Migracion a PostgreSQL, pruebas de bloqueos y planes antes de produccion. |
| Limites locales no coordinados entre replicas | Alta al escalar | Alto | Una instancia local documentada; trasladar cuota/bulkhead distribuido al gateway en produccion. |
| Reintentos consumen tiempo de worker | Alta en caida de RCI | Alto | Cuatro llamadas simultaneas, timeouts de conexion/lectura/operacion, lote de ocho y backoff. Pendiente circuit breaker compartido y alerta de backlog. |
| Modificaciones de datos mientras se recorre cursor | Media | Medio | Ventana cerrada al inicio y orden estable; las nuevas escrituras quedan para la siguiente descarga. No ofrece snapshot MVCC de importaciones retroactivas; no mutar historial ni importar atrasados durante conciliacion. |
| Regresiones o falsa confianza por mocks | Media | Alto | 224 casos Maven, incluidos contrato e integración H2/WebFlux, y seis flujos contra el JAR real con mTLS y reinicio de ambos procesos. No afirmo cobertura exhaustiva: faltan carga mixta, revocación y restauraciones productivas. |

## Qué priorizaría antes de producción

1. **Conciliación de pendientes:** definir responsable, alerta antes de siete
   días y procedimiento para resolver una referencia incierta. No agregué un
   endpoint administrativo porque el enunciado limita la superficie pública.
2. **Motor y carga reales:** repetir planes, bloqueos, rollback y presupuesto
   con PostgreSQL y descargas ERP concurrentes con APP. H2 local no demuestra
   el comportamiento de una tabla global de 214 millones de filas.
3. **Secretos y perímetro:** vault/rotación, volumen y backups cifrados, canal
   privado del gateway y cuotas coordinadas entre réplicas.
4. **Integración verificable:** extender la comprobación mTLS del JAR a
   vencimiento/revocación y cortes en todas las ventanas inciertas. Ya compruebo
   certificado obligatorio, API key y reinicio de ambos procesos. El contrato
   JSON de Maven no prueba por sí solo la identidad del servidor.

No resolvería una operación incierta devolviendo dinero ni generando una nueva
referencia. Prefiero dejar un pendiente visible que fabricar una certeza que
puede convertirse en doble pago.
