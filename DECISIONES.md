# Registro de decisiones — DS-BE-20261119-s6ze

Inicio: 2026-12-14 19:21 -05:00 · Fin de la Parte 1: pendiente · Fin: pendiente

Esta entrega se construye por etapas: funcionalidad primero, pruebas unitarias y
de contrato despues, por indicacion del solicitante. No se declara completa la
prueba tecnica mientras falten esas pruebas.

## Supuestos

| # | Supuesto | Por que lo asumi | Que cambiaria si es falso |
|---|---|---|---|
| 1 | Los saldos iniciales ya incorporan el historial migrado. | El extracto no es el libro contable completo. | Reconciliar saldos antes de importar. |
| 2 | El dia bancario usa America/Bogota; GMF no consume limite diario. | El limite habla de valor transferido. | Ajustar politica de limite y zona. |
| 3 | Una operacion rechazada libera cupo diario. | No se envio dinero y se revierte el debito. | Contabilizar tambien rechazos. |
| 4 | El servicio solo se expone a traves de un gateway confiable. | El encabezado de identidad no tiene firma propia. | Agregar autenticacion entre gateway y servicio. |

## Decisiones

### D-01 Java 17 y Spring Boot WebFlux
- **Tema:** stack
- **Contexto:** El solicitante exige Java y WebFlux; Java 17 esta disponible localmente.
- **Alternativas consideradas:** MVC/JDBC es sencillo pero bloqueante; WebFlux/R2DBC mantiene el flujo reactivo.
- **Decision:** WebFlux, Reactor, WebClient y R2DBC; Maven Wrapper.
- **Por que:** Evitar bloquear event loops, especialmente ante RCI lenta.
- **Consecuencias y trade-offs:** Mayor cuidado con transacciones reactivas; sin JPA ni llamadas block().
- **Donde se ve:** pom.xml, BankApplication.java.

### D-02 Monolito modular con puertos y adaptadores
- **Tema:** arquitectura
- **Contexto:** Solo tres entidades y tres endpoints.
- **Alternativas consideradas:** Microservicios agregan operacion; capas acopladas al framework dificultan aislar reglas.
- **Decision:** Dominio Java, casos de uso y puertos; adaptadores HTTP, SQL y RCI.
- **Por que:** Bajo acoplamiento sin crear modulos Maven o servicios innecesarios.
- **Consecuencias y trade-offs:** Se comparte proceso; separacion por paquetes e interfaces.
- **Donde se ve:** paquetes domain, application, infrastructure.

### D-03 Base relacional local persistente
- **Tema:** datos
- **Contexto:** Ejecucion local sin depender de un servidor instalado.
- **Alternativas consideradas:** PostgreSQL es preferible en produccion; H2 en memoria pierde el estado al reiniciar.
- **Decision:** H2 en archivo con R2DBC, restricciones e indices SQL; semillas no destructivas.
- **Por que:** Permite ejecutar y demostrar persistencia con Java solamente.
- **Consecuencias y trade-offs:** Una instancia por archivo; no afirmar escalabilidad de produccion con H2. Migrar SQL y validar planes/bloqueos en PostgreSQL antes de operar el banco.
- **Donde se ve:** application.yml, schema.sql, data.sql.

### D-04 Pruebas automatizadas aplazadas, no omitidas del alcance final
- **Tema:** proceso
- **Contexto:** Se solicita concentrarse primero en lo funcional.
- **Alternativas consideradas:** Implementar toda la bateria ahora; entregar sin verificar.
- **Decision:** Compilar y verificar flujos reales ahora; unitarias y contrato en segunda etapa.
- **Por que:** Respetar la secuencia solicitada sin afirmar calidad no demostrada.
- **Consecuencias y trade-offs:** No satisface todavia el criterio final del enunciado.
- **Donde se ve:** README.md, seccion de validacion.

## Lo que deje fuera y por que

Pruebas unitarias y de contrato: segunda etapa solicitada. Sin UI, autenticacion
real ni despliegue cloud: fuera del enunciado.

## Si tuviera mas tiempo

Completar pruebas automatizadas y verificar carga representativa en PostgreSQL.
