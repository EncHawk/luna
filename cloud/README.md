# Luna's cloud

One [Modal](https://modal.com) app, `luna-cloud`, with two servers for the testers' phones:

| Server | Runs | For |
| --- | --- | --- |
| `engine` | Stockfish, the phone's version (`android/engine/stockfish.properties`), on 8 CPU cores | Game reviews, the Analyze tab, and the engine facts Luna talks about |
| `luna` | llama-server with Luna's model (the phone's file, same checksum) on an L4 or A10 GPU | Everything Luna says |

The app sends positions, the depth and the number of lines from **that player's own settings**. Reviews and analysis are never done on the phone instead, not even offline. Play, puzzles, training and openings stay on the phone.

Luna's own facts always use depth 18 and three lines: that is what the model was trained on.

## Deploy

```sh
uv tool install modal && modal setup     # once
modal deploy cloud/luna_cloud.py
```

Deploying again replaces the servers without changing their addresses, so installed apps keep working.

## Testers

Everyone with the app is a tester. The build puts one Modal proxy token into it, read from `android/local.properties` (never committed):

```properties
luna.cloud.engineUrl=https://<workspace>--luna-cloud-engine.ap-south.modal.direct
luna.cloud.lunaUrl=https://<workspace>--luna-cloud-luna.ap-south.modal.direct
luna.cloud.token=<Modal-Key>.<Modal-Secret>
```

`modal workspace proxy-tokens create --name luna-testers` makes one, and `modal workspace proxy-tokens allow <token-id> main` lets it in (without that the answer is 401 "Webhook token not found"). Requests without it are refused before a container starts. The token can be read out of the APK, so treat it as shared: to lock everybody out, delete it with `modal workspace proxy-tokens delete`, then build with a new one.

A release build stops if these lines are missing. `-Pluna.onPhone` builds the app that runs everything on the phone.

## Saved searches

A finished search at depth 18 to 22 is kept in a Modal Dict that all testers share, so the same position at the same depth and number of lines comes back without a new search. It holds positions and Stockfish's lines, nothing about who asked. An entry is dropped after 7 days without use, and a new Stockfish version starts with an empty one. The depths are `CACHED_DEPTHS` in `engine_server.py`; the app marks the same range as recommended (`Settings.RECOMMENDED_DEPTH`), so change both together.

`modal dict list` shows it, and `modal dict clear <name>` empties it.

## Costs

Both servers sleep when unused and cost nothing then; the first request wakes them. `max_containers` in `luna_cloud.py` limits how much can run at once. It is not a spending limit: set that as the workspace budget in Modal's settings.

```sh
modal billing summary                    # this month
modal app logs luna-cloud                # one line per search: positions, depth, seconds
modal app stop luna-cloud                # off; reviews, analysis and Luna stop working in the app
```

## Test

```sh
cd android && ./gradlew :app:testDebugUnitTest --tests '*.RealCloudTest' -Pluna.testCloud -x buildLlamaServer -x buildStockfish
```

runs the app's own code against the deployed servers (it uses a few cents).
