# Obsi Refill (addon de Meteor Client, 1.21.11)

Tres módulos pensados para construir logos grandes en el cielo (una capa de obsidiana) en servidores de anarquía, junto con un printer (por defecto `kek-printer`, de Musheor). El printer no viene incluido.

## Módulos

### obsi-refill (Player)
Mantiene el inventario con material mientras el printer construye.
- Cuando te queda el `minimo` de obsidiana (o llorona) o menos, saca de una shulker ya puesta con material. Si no hay, pone una del inventario (por defecto boca abajo), saca todo y la deja puesta.
- Si no te quedan shulkers, viaja a los cofres, saca shulkers/obsidiana y vuelve al punto de construcción.
- Pausa el printer mientras recarga y lo vuelve a prender.
- Si un cofre no tiene el material, lo salta y cada vez espera más para volver a abrirlo (x2, x4, x8, x16). Avisa en el chat qué cofre estaba vacío.
- Si las coordenadas de un cofre no existen, no vuelve a ir ahí por 10 minutos.
- Los cofres encontrados por escaneo (`buscar-radio`) se re-escanean cada 15 s y se ignoran si ya no están.

### obsi-defensa (Combat)
Si te pega un mob hostil o un jugador (los amigos de Meteor se ignoran), lo enfrenta con críticos sin caminar al vacío. Come manzana de oro con poca vida y comida normal con hambre. Pausa a obsi-refill y al printer mientras tanto.

### obsi-avance (World) - NUEVO
Cuando el printer completa su zona y se apaga solo, camina al siguiente punto de tu lista (`puntos`) y lo vuelve a prender. Cubre el problema del radio máximo del printer.
- Uno por línea en `puntos`: `x y z`, en el orden en que querés avanzar por el logo.
- Solo avanza si el printer estuvo prendido y después se apagó. Si lo apagás a mano mientras obsi-avance está prendido, también va a avanzar: apagá obsi-avance primero.
- No avanza mientras obsi-refill u obsi-defensa estén trabajando.
- Si no llega a un punto en `timeout-punto` segundos, lo salta.
- El path manager solo camina por bloques que ya existen: poné los puntos sobre lo ya construido.

## Receta para un sky logo
1. En el printer apagá su `auto-restock` (obsi-refill ya se encarga) y no uses el módulo `Refill` de Musheor a la vez.
2. obsi-refill: `items` = obsidiana (y llorona si usás), orientación **ABAJO** si el logo está en el techo de construcción.
3. Dejá la lista `cofres` vacía y usá `buscar-radio` para que encuentre los cofres cerca, así no dependés de coordenadas viejas.
4. obsi-avance: cargá los puntos en orden y prendelo después de arrancar el printer.

## Limitaciones
- Las shulkers vacías quedan puestas en el mundo (en el cielo no hay forma de recogerlas).
- Los viajes a cofres usan el path manager: los cofres tienen que estar conectados a donde estás.
- obsi-defensa puede confundir daño que no es de golpe (caída, veneno, hambre) con un ataque.

## Compilar
`./gradlew build` con Java 21. El jar queda en `build/libs`.
