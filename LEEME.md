# UHC para Paper 26.3

## Compilar (Arch)
    sudo pacman -S --needed jdk25-openjdk gradle
    cd uhc
    JAVA_HOME=/usr/lib/jvm/java-25-openjdk gradle build

El jar queda en build/libs/UHC-1.0.0.jar. Copialo a plugins/ y reinicia el servidor.

## Preparar los equipos
    /team add rojo
    /team join rojo Pepe
    /team join rojo Juan
    /team modify rojo color red
    /team modify rojo friendlyFire false   (opcional)

Luego: /uhc start
Quien este en modo espectador al empezar no juega.

## Comandos (solo OP)
    /uhc start | stop | pausa | reanudar | estado
    /uhc tiempo set 1h30m      tiempo restante de la fase actual
    /uhc tiempo add 10m        (o "quitar 10m")
    /uhc reducir               empieza a cerrar el borde ya
    /uhc borde 500 5m          mueve el borde a mano (sin tiempo = al instante)
    /uhc area 3000             tamano inicial y zona de reparto
    /uhc final 50              tamano final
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
