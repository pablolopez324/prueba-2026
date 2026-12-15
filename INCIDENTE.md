# Incidente del 1 de octubre de 2026

## Cronologia y evidencia

| Hora | Evidencia del registro | Interpretacion |
|---|---|---|
| 07:58–08:00 | Lineas 1–5: p95 180–210 ms; CPU 31–34%; ERP comienza descarga. | Servicio sano antes de paginacion profunda. |
| 08:01–08:05 | Lineas 6, 8, 10, 13–14: pagina 180 tarda 1.940 ms; OFFSET 59.950 tarda 9.410 ms. | El costo crece con la profundidad, no con el tamano devuelto. |
| 08:05–08:07 | Lineas 15–19: cuentas pequenas esperan conexion; CPU 95–99%; pool y cola saturados. | Una descarga monopoliza recursos compartidos. Duplicar el pool agrava CPU y cola. |
| 08:08–08:20 | Lineas 21–28: reinicios no eliminan consultas costosas; Index Scan lee 130.000 filas para devolver 50. | Se reproduce la demanda y el trabajo desperdiciado. |
| 08:31–08:38 | Lineas 29–31: cache tiene 3% de acierto; pagina 9.100 tarda 61.200 ms. | Cada pagina es distinta; cache no corrige la forma de acceso. |
| 08:41–08:47 | Lineas 32–36: termina una descarga y se detiene otra; CPU y p95 vuelven a normalidad. | Recuperacion coincide con el fin de consumidores de paginacion profunda. |

## Hipotesis descartadas o no demostradas

- **Pico general de trafico:** linea 40: 61 rps frente a 58 rps el dia 15,
  pero CPU 98–99% frente a 41%. El volumen por si solo no explica la diferencia.
- **Falta de conexiones:** ampliar 40 a 80 no ayuda (18–19). La DB ya esta
  saturada; permitir mas trabajo aumenta la contencion.
- **Ausencia absoluta de indice:** lineas 24 y 38 muestran un indice por cuenta
  y fecha. Un indice no evita recorrer y descartar las filas del OFFSET.
- **RCI como causa principal:** linea 12 demuestra lentitud de RCI, pero el
  deterioro comienza con consultas profundas antes de esa alerta y revierte
  cuando paran las descargas. Es un riesgo concurrente, no la explicacion principal.
- **Fuga de memoria:** las pausas GC son reales (9, 20), pero no hay heap dump
  ni evidencia de fuga. Son compatibles con presion por trabajo encolado.

## Causa raiz

Paginacion `LIMIT/OFFSET` profunda sobre cuentas masivas, sin rango temporal ni
control por consumidor. Cada pagina relee y descarta un prefijo creciente:
descargar N filas en paginas de k puede costar aproximadamente N²/(2k) filas
recorridas. Las 9.214 paginas de una cuenta explican mucho mas trabajo que el
moderado aumento de rps. DB, conexiones y colas compartidas propagan la
degradacion a usuarios de cuentas pequenas.

La causa registrada como «pico de trafico» en linea 37 es insuficiente.

## Prevencion implementada

- `MovementService`: rango inclusivo de hasta 31 dias; historia de 13 meses;
  paginas de 1–200; sin numero de pagina ni conteo total.
- `R2dbcBankLedger.movements`: proyeccion de cinco columnas, comparacion por
  `(occurred_at,id)` e indice `ix_movements_seek`. El id desempata fechas iguales.
- `SignedPageCursors`: cursor firmado, ligado a cliente/cuenta, filtros,
  frontera temporal y vencimiento; no contiene cuentas ni documentos en claro.
- `ClientAdmissionFilter`: 120 solicitudes/minuto por cliente, cuatro
  simultaneas por cliente y 128 globales; respuesta explicita 429.
- Pool SQL acotado a 12; pool HTTP de RCI separado, cuatro envios simultaneos.
  Nunca se mantiene una transaccion SQL mientras se espera a la RCI.

## Validacion y limites

El presupuesto se mide con `scripts\Measure-Movements.ps1`. La semilla dio
p95 25,40 ms. Se genero ademas una base aislada con dos millones de movimientos
en 13 meses y se recorrieron 80 paginas de 200.

La primera prueba fallo: p95 766,10 ms. `EXPLAIN ANALYZE` mostro 151.903
filas recorridas y ordenamiento completo de la ventana, aun con indice.
Agregar el prefijo constante account_number al ORDER BY habilito index sorted;
eliminar la cota superior redundante de la ventana y conservar la frontera
fecha/id del cursor elimino la lectura de prefijos. La primera frontera usa
id minimo para excluir exactamente el limite temporal. El orden visible sigue
siendo fecha/id DESC porque todos los resultados son de la misma cuenta.

Plan final: scanCount 201 para LIMIT 201. Nueva medicion: p95 **45,92 ms**,
maximo 66,53 ms, exit code 0, una solicitud en vuelo. Este resultado demuestra
el escenario local medido, NO una tabla global de 214 millones ni carga mixta
ERP/APP. Los planes de PostgreSQL y el aislamiento bajo concurrencia siguen
siendo una puerta obligatoria antes de produccion.

Alertar por p95, conexiones ocupadas, 429/503, cola y antiguedad de
transferencias pendientes; no registrar documentos ni cuentas completas.
