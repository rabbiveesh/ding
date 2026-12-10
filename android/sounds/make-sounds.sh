#!/bin/sh
# Makes the sounds that come with the app (res/raw), from formulas, so they carry no
# third-party rights. Run from android/: sounds/make-sounds.sh
set -eu
out=app/src/main/res/raw
make() { # name, duration in seconds, ffmpeg aevalsrc expression
    expr=$(printf '%s' "$3" | sed 's/,/\\,/g') # commas inside a filter's options are escaped
    ffmpeg -loglevel error -y -f lavfi -i "aevalsrc=$expr:s=48000:d=$2" -ac 1 -c:a libopus -b:a 48k "$out/$1.ogg"
}
# Two notes a fifth apart, each fading out.
make ding_chime 2 "0.5*sin(2*PI*880*t)*exp(-3*t)+0.4*sin(2*PI*1320*(t-0.35))*exp(-3*(t-0.35))*gte(t,0.35)"
# A bell: a few inharmonic partials with a long fade.
make ding_bell 3 "0.35*(sin(2*PI*523*t)+0.6*sin(2*PI*1307*t)+0.4*sin(2*PI*2093*t)*exp(-2*t))*exp(-1.2*t)"
# Four short beeps, then a pause.
make ding_beeps 1.6 "0.5*sin(2*PI*1000*t)*lt(mod(t,0.25),0.12)*lt(t,1)"
