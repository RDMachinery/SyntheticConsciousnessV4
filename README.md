# Synthetic Consciousness V4

**How much of each of Igor Aleksander's five axioms does a creature need, when thinking and moving are paid for from the same store of energy?**

A real robot runs its motors and its processor from one battery. V4 gives an artificial creature the same bargain, then breeds a population of them to see which strengths survive.

![The creature window](screenshot-creature.png)

## What it is

V4 is the V3 creature: five axioms (presence, imagination, attention, planning and emotion) in a sealed mind that knows only what its senses tell it. It has to find food and avoid a predator. V4 adds three things.

- **Dials.** Each axiom has a strength from 0 to 100%, fixed at birth. Turning it down makes the creature do less work.
- **An energy bill.** Every step of computing is counted and paid for, at one price for all five axioms. Nobody sets a price for each axiom. Remembering is charged for too.
- **Breeding.** A genetic algorithm sets the strengths. It sees how long each creature lived, and nothing else.

"Synthetic consciousness" is meant here in Aleksander's engineering sense: a machine built to have the five mechanisms he proposed. The program makes no claim that the creature has experiences.

## Running it

You need Java 17 or later. There is nothing to install or build.

```
java SyntheticConsciousnessV4.java          opens the window
java SyntheticConsciousnessV4.java test     checks the program (several minutes)
java SyntheticConsciousnessV4.java all      runs every experiment, overnight
java SyntheticConsciousnessV4.java help     lists the other commands
```

`all` times your computer first, tells you how long the work should take, and asks before it starts. Results go into a folder called `results`, ending with a plain-English `report.txt`. If it is interrupted, run it again and it carries on from the last saved generation. On a Mac it also stops the computer from going to sleep until the work is done. Leave it plugged in with the lid open; the screen can lock as usual.

## What each dial does

| Axiom | At 50% | At 0% |
| --- | --- | --- |
| Presence | Remembers at most 213 of the 425 cells in its world | Only this instant exists |
| Imagination | Pictures things only within 20 steps, with 6 possible predators | Only moves already made or in plain view |
| Attention | Chooses where to look on every second step | The eye sweeps round in a fixed order |
| Planning | Weighs up the nearest half of the places it can reach | The strongest feeling grabs the nearest thing |
| Emotion | Feelings are halfway between live and fixed values | Feelings are fixed |

## How we try to catch ourselves out

- **It is still V3 underneath.** At 100%, and with each axiom at 0%, V4 makes exactly the same moves as the published V3 program over 600 lives.
- **Two dummy axioms** cost energy and do nothing. One is expensive and one is cheap. If evolution fails to remove the expensive one, the report says at the top that no conclusion may be drawn.
- **Random breeding** shows where the strengths drift when parents are picked by lottery.
- **Free thinking** shows which dials move for reasons other than energy.
- **Worlds are never reused.** No creature is judged in a world that helped to choose it.
- **The count is checked against the clock.** Each stage's share of counted steps is set beside its share of running time.
- **The energy account must balance** over whole lives.

## Limits

- The results are about this creature, this program and this kind of world.
- A better-written imagination would cost less.
- "50%" means what the table above says. Percentages for different axioms cannot be compared with each other.
- Emotion costs almost nothing to compute, so evolution has almost no energy reason to turn it down.
- Counted steps stand in for a battery's drain. They do not measure it.

## Credits

Designed by Mario Gianota. Requirements, design and program written with Claude (Anthropic). Based on the five axioms of Igor Aleksander.
