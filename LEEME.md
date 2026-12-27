# UHC Duos para Paper 26.3

## Compilar (Arch)
    sudo pacman -S --needed jdk25-openjdk gradle
    cd uhc-duos
    JAVA_HOME=/usr/lib/jvm/java-25-openjdk gradle build

El jar queda en build/libs/UHC-Duos-1.0.0.jar. Copialo a plugins/ y reinicia el servidor.

## Duos
No hace falta crear equipos a mano. Entrad y haced `/uhc start`: todos empiezan solos y lejos unos de otros.
Quien este en modo espectador al empezar no juega.

- A menos de 150 bloques de otro jugador libre sale la distancia; a menos de 50 los dos brillan.
- El primero que hace clic derecho al otro escribe el nombre del equipo en una ventana.
- Cada equipo sale con un color al azar y sin repetir; se cambia con `/team color <nombre o #RRGGBB>` (rojo, marron, fucsia...).
  El nombre sale como **[Equipo]** Nick con ese color.
  Cada equipo puede cambiar su nombre una vez con `/team nombre <nombre>`.
  Al cerrarse el borde hay 30 segundos para un ultimo cambio (se pone dos veces para confirmar).
- A quien descubres pegandole le ves el nombre en tabulador, chat, logros y muerte.
  El /team de vanilla queda en `/minecraft:team`.
- Nombres ocultos (cabeza, tabulador, chat y muertes) y todos con la skin de Mynxed salvo tu companero.
- A la 1h45 de partida se empareja al azar a quien siga solo.

Para ocultar las skins hace falta SkinsRestorer, y para ver la de tu companero, PacketEvents.
Antes de reducir, cada duo se ve entre si en el locator bar (tambien necesita PacketEvents).

## Comandos (solo OP)
    /uhc start | stop | pausa | reanudar | estado
    /uhc tiempo set 1h30m      tiempo restante de la fase actual
    /uhc tiempo add 10m        (o "quitar 10m")
    /uhc reducir               empieza a cerrar el borde ya
    /uhc borde 500 5m          mueve el borde a mano (sin tiempo = al instante)
    /uhc area 3000             tamano inicial y zona de reparto
    /uhc final 50              tamano final
    /uhc locator on|off        locator bar de quien no tiene equipo (al reducir lo ven todos)
    /uhc duracion 30m          cuanto tarda en cerrarse
    /uhc config                ver todas las opciones
    /uhc config <opcion> <valor>
    /uhc reload                tras editar config.yml a mano


## Deathmatch
Se lanza a mano con una partida en marcha. Prepara antes la zona:

    /uhc centrodm              usa tu posicion (o /uhc centrodm 100 -200)
    /uhc areadeathmatch 40     radio del circulo donde aparecen los equipos
    /uhc lowdm 50              altura minima final
    /uhc highdm 90             altura maxima final
    /uhc tiempodm 5m           cuanto tardan en cerrarse los limites
    /uhc bordedm 20            lado final del borde lateral
    /uhc deathmatch            empezar

Los limites de altura empiezan en los del mundo (-64 y 320) y se van cerrando.
Fuera de ellos se recibe dano. /uhc pausa, reanudar y tiempo tambien valen.

Los cambios por comando se guardan en plugins/UHC/config.yml.
Si el servidor se reinicia a media partida, se recupera en pausa: /uhc reanudar.
