<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/images/roadways-dark.svg">
    <img src="docs/images/roadways-light.svg" alt="Roadways" height="72">
  </picture>
</h1>

[![CI status](https://img.shields.io/github/actions/workflow/status/AssemblyEngineers/assembly-roadways/verify.yml?branch=main&label=CI)](https://github.com/AssemblyEngineers/assembly-roadways/actions/workflows/verify.yml?query=branch%3Amain)
[![Apache License 2.0](https://img.shields.io/github/license/AssemblyEngineers/assembly-roadways?label=license&color=blue)](LICENSE)

Roadways lays roads in Minecraft, and the places where they meet. You write the corners of a road,
its width and its type, and it lays the lanes, curbs and crossings. It is an extension for
[Assembly Engine](https://github.com/AssemblyEngineers/assembly-engine), which shows you every block before it changes one.

[Roadways 0.1.0](https://github.com/AssemblyEngineers/assembly-roadways/releases/tag/v0.1.0) is the first release. The
[release notes](docs/release-notes.md) say what it needs and where its limits are.

With Assembly Engine 0.7.0, put your road designs in the world's assembly folder.
The [first street walkthrough](docs/first-street.md) takes you from the downloads
to a street with a bridge and a crossing in a sandbox. The
[installation instructions](docs/reference.md#install-in-a-world) cover the world
and its components.

[Website](https://assemblyengine.org) ·
[Reference](docs/reference.md) ·
[Road types](docs/types.md)

| Crossing | Roundabout | Street grid |
| :---: | :---: | :---: |
| <img src="docs/images/crossing.png" width="270" alt="Two streets crossing, with rounded sidewalks, crosswalks and signals"> | <img src="docs/images/roundabout.png" width="270" alt="Four streets meeting at a roundabout with a green island"> | <img src="docs/images/street-grid.png" width="270" alt="A grid of lanes and wider main streets on grass"> |

## What it builds

- Streets, roads and paths, with strips you choose for lanes, curbs and sidewalks
- Crossings, T junctions and roundabouts, with crosswalks and stop lines
- Interchanges, with ramps between the main roads
- Whole street grids, proposed in one go for you to change
- Routes through the points you name, fitted to the ground and around what you want to avoid

Seven interchanges come with it, and you can write your own. Three of them, seen from above:

| Cloverleaf | Stack | Trumpet |
| :---: | :---: | :---: |
| <img src="docs/interchanges/std_clover.png" width="270" alt="A cloverleaf interchange from above"> | <img src="docs/interchanges/std_stack.png" width="270" alt="A stack interchange from above"> | <img src="docs/interchanges/std_trumpet.png" width="270" alt="A trumpet interchange from above"> |

## What it looks like

A garden path with one sharp bend:

```
road_type garden_path {
  max_grade = 1/6
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = path use = walk paint = surface },
    { name = right use = edge width = 1 paint = edge }
  ]
}

road garden_walk {
  line = [[8, 64, 8], [24, 64, 8], [24, 64, 24]]
  width = 5
  type = garden_path
}
```

The two edges take one block each and the path takes the other three. Add `radius = [4]` to the road
to round the bend.

## Status

Roadways is under active development. Try it on a copy of your world first, and keep a backup.
If a road edit stops, see how to [move a road through a built tunnel](docs/reference.md#moving-a-road-through-a-built-tunnel).
Report a bug or suggest an idea in the [issues](https://github.com/AssemblyEngineers/assembly-roadways/issues).

## Working on Roadways

You need Java 25 and Python 3.10 or newer. The [build instructions](docs/reference.md#build-and-check)
cover the rest.

- [Reference](docs/reference.md): roads, meetings, interchanges, building and testing
- [Road and junction types](docs/types.md)
- [Routes](docs/routes.md)
- [Saved formats](docs/formats.md)
- [Contributor instructions](AGENTS.md): the rules of this repository

## License

[Apache License 2.0](LICENSE)
