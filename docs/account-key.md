# The account key

Every account has a drawing of a key whose teeth come from its address. The same teeth form the lower edge of the green band on the home screen. Web and Android must draw the same shape.

## Depths

An account's key always comes from its EVM address. Take the address without `0x`, ignoring upper and lower case. Digit `i` is the hexadecimal value of character `i`.

An address of another kind of network, such as TRON, has no hexadecimal form of its own. Take the Keccak-256 hash of its text instead, also in hexadecimal. This is used only for recipients.

```
depth(i) = digit(i) mod 5
```

The result is 0 (no cut) to 4 (deepest cut). The key uses digits 0 to 6. `shared/test-vectors/account-key.json` has examples.

## Key shape

The drawing is 119 wide and 37 high.

- Head: a circle at (18.5, 18.5) with radius 18, and a hole at (11.5, 18.5) with radius 5.
- Blade: from x = 30 to a tip at (117, 17.5), with its top at y = 10 and its bottom at y = 27.
- Shoulder: a block from (30, 27) to (36, 31).
- Cut `i`: centred at x = 45 + 10 × i, 8.8 wide at the bottom, 4.8 wide at the top, and 2.7 × depth high.

## Band edge

Repeat a 56-wide unit across the screen, one per digit, and start again from digit 0 after the last digit. The edge is 18 high. Cut `i` starts at 16% of the unit, spans 68% of it, has 45-degree sides, and is 3.5 × depth high.

## Limits

Seven teeth with five depths give fewer than 80,000 shapes, so many addresses share one, and an attacker can find a match quickly. The key helps people recognise their own accounts. It never replaces comparing the address, and the interface must not suggest that it does.
