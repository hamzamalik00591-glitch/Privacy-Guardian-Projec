
package com.example.ludogame

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.random.Random

private val colors = listOf(
    Color(0xFFE53935),
    Color(0xFF43A047),
    Color(0xFFFDD835),
    Color(0xFF1E88E5)
)

private val names = listOf("Red", "Green", "Yellow", "Blue")
private val starts = listOf(0, 13, 26, 39)

private val track = buildList {
    for (c in 1..14) add(1 to c)
    for (r in 2..14) add(r to 14)
    for (c in 13 downTo 1) add(14 to c)
    for (r in 13 downTo 2) add(r to 1)
}

data class GameState(
    val tokens: List<List<Int>> = List(4) { List(4) { -1 } },
    val currentPlayer: Int = 0,
    val dice: Int = 0,
    val message: String = "Roll the dice to begin.",
    val winner: Int = -1
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme {
                LudoApp()
            }
        }
    }
}

@Composable
fun LudoApp() {
    val context = androidx.compose.ui.platform.LocalContext.current

    val preferences = remember {
        context.getSharedPreferences("LudoSettings", 0)
    }

    var accepted by remember {
        mutableStateOf(preferences.getBoolean("agreement", false))
    }

    var showPermissions by remember { mutableStateOf(false) }

    var playerCount by remember { mutableStateOf(2) }

    var game by remember { mutableStateOf(GameState()) }

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    val photoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { }

    when {
        !accepted -> {
            AgreementScreen(
                onAccept = {
                    preferences.edit()
                        .putBoolean("agreement", true)
                        .apply()

                    accepted = true
                    showPermissions = true
                }
            )
        }

        showPermissions -> {
            PermissionScreen(
                onCamera = {
                    cameraLauncher.launch(Manifest.permission.CAMERA)
                },
                onLocation = {
                    locationLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                },
                onStorage = {
                    photoLauncher.launch(
                        PickVisualMediaRequest(
                            ActivityResultContracts.PickVisualMedia.ImageOnly
                        )
                    )
                },
                onSkip = {
                    showPermissions = false
                },
                onContinue = {
                    showPermissions = false
                }
            )
        }

        else -> {
            GameScreen(
                game = game,
                playerCount = playerCount,
                onPlayerCount = {
                    playerCount = it
                    game = GameState()
                },
                onRoll = {
                    if (game.dice == 0 && game.winner == -1) {
                        val number = Random.nextInt(1, 7)

                        game = game.copy(
                            dice = number,
                            message = "${names[game.currentPlayer]} rolled $number."
                        )
                    }
                },
                onMove = { tokenIndex ->
                    game = moveToken(
                        game,
                        tokenIndex,
                        playerCount
                    )
                }
            )
        }
    }
}

@Composable
fun AgreementScreen(onAccept: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF4F4F4))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("🎲 LUDO GAME", fontSize = 30.sp, fontWeight = FontWeight.Bold)

        Spacer(Modifier.height(24.dp))

        Text(
            "User Agreement",
            fontSize = 23.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(16.dp))

        Text(
            "Welcome to Ludo Game.\n\n" +
                    "This application provides a local Ludo board game.\n\n" +
                    "Camera access is optional and is requested only when you tap its button.\n\n" +
                    "Location access is optional. This version does not collect or transmit your location.\n\n" +
                    "Photos can be selected through Android Photo Picker.\n\n" +
                    "You can skip optional permissions and still play the game.",
            fontSize = 16.sp
        )

        Spacer(Modifier.height(24.dp))

        Button(
            onClick = onAccept,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("I Accept the Agreement")
        }
    }
}

@Composable
fun PermissionScreen(
    onCamera: () -> Unit,
    onLocation: () -> Unit,
    onStorage: () -> Unit,
    onSkip: () -> Unit,
    onContinue: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            "Optional Permissions",
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(12.dp))

        Text(
            "These permissions are not required to play Ludo. " +
                    "You can grant them individually or skip this screen."
        )

        Spacer(Modifier.height(20.dp))

        Button(
            onClick = onCamera,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Allow Camera")
        }

        Button(
            onClick = onLocation,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Allow Location")
        }

        Button(
            onClick = onStorage,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Choose Photo")
        }

        Spacer(Modifier.height(20.dp))

        OutlinedButton(
            onClick = onSkip,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Skip Permissions")
        }

        TextButton(onClick = onContinue) {
            Text("Continue")
        }
    }
}

@Composable
fun GameScreen(
    game: GameState,
    playerCount: Int,
    onPlayerCount: (Int) -> Unit,
    onRoll: () -> Unit,
    onMove: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF4F4F4))
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("🎲 LUDO", fontSize = 28.sp, fontWeight = FontWeight.Bold)

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Players:")
            listOf(2, 3, 4).forEach { count ->
                TextButton(onClick = { onPlayerCount(count) }) {
                    Text(
                        "$count",
                        fontWeight = if (playerCount == count)
                            FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }

        Text(
            if (game.winner >= 0)
                "${names[game.winner]} wins!"
            else
                "${names[game.currentPlayer]}'s turn",
            color = colors[if (game.winner >= 0) game.winner else game.currentPlayer],
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )

        Text(game.message, fontSize = 13.sp)

        Spacer(Modifier.height(8.dp))

        Board(game = game, playerCount = playerCount)

        Spacer(Modifier.height(10.dp))

        Text(
            "Dice: ${if (game.dice == 0) "—" else game.dice}",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold
        )

        Button(
            onClick = onRoll,
            enabled = game.dice == 0 && game.winner == -1
        ) {
            Text("ROLL DICE")
        }

        Text("Choose a token to move:", fontSize = 13.sp)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            for (token in 0..3) {
                val position = game.tokens[game.currentPlayer][token]

                Button(
                    onClick = { onMove(token) },
                    enabled = canMove(game, token),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors[game.currentPlayer]
                    ),
                    contentPadding = PaddingValues(6.dp)
                ) {
                    Text(
                        "T${token + 1}\n" +
                                if (position == -1) "Home" else "$position",
                        fontSize = 11.sp
                    )
                }
            }
        }

        TextButton(
            onClick = {
                onPlayerCount(playerCount)
            }
        ) {
            Text("Reset Game")
        }
    }
}

@Composable
fun Board(game: GameState, playerCount: Int) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        val cellSize = maxWidth / 15

        Column {
            for (r in 0..14) {
                Row {
                    for (c in 0..14) {
                        val cell = r to c
                        val trackIndex = track.indexOf(cell)

                        val tokenPositions = mutableListOf<Int>()

                        for (p in 0 until playerCount) {
                            for (t in 0..3) {
                                val position = game.tokens[p][t]

                                val tokenCell = when {
                                    position == -1 -> homeCell(p, t)
                                    position in 0..51 ->
                                        track[(starts[p] + position) % 52]
                                    position in 52..57 ->
                                        homeLaneCell(p, position - 52)
                                    else -> null
                                }

                                if (tokenCell == cell) {
                                    tokenPositions.add(p)
                                }
                            }
                        }

                        val homePlayer = when {
                            r <= 5 && c <= 5 -> 0
                            r <= 5 && c >= 9 -> 1
                            r >= 9 && c >= 9 -> 2
                            r >= 9 && c <= 5 -> 3
                            else -> -1
                        }

                        val bg = when {
                            r in 6..8 && c in 6..8 -> Color(0xFFFFD54F)
                            trackIndex >= 0 -> Color.White
                            homePlayer >= 0 -> colors[homePlayer].copy(alpha = 0.65f)
                            else -> Color(0xFFE0E0E0)
                        }

                        Box(
                            modifier = Modifier
                                .size(cellSize)
                                .padding(0.5.dp)
                                .background(bg, RoundedCornerShape(2.dp))
                                .border(0.3.dp, Color.Gray),
                            contentAlignment = Alignment.Center
                        ) {
                            if (tokenPositions.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize(0.85f)
                                        .background(
                                            colors[tokenPositions.first()],
                                            CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        names[tokenPositions.first()].first().toString(),
                                        fontSize = 8.sp,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            } else if (trackIndex >= 0) {
                                Text("•", fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

fun homeCell(player: Int, token: Int): Pair<Int, Int> {
    val positions = listOf(
        listOf(2 to 2, 2 to 4, 4 to 2, 4 to 4),
        listOf(2 to 10, 2 to 12, 4 to 10, 4 to 12),
        listOf(10 to 10, 10 to 12, 12 to 10, 12 to 12),
        listOf(10 to 2, 10 to 4, 12 to 2, 12 to 4)
    )

    return positions[player][token]
}

fun homeLaneCell(player: Int, step: Int): Pair<Int, Int> {
    return when (player) {
        0 -> 2 + step to 7
        1 -> 7 to 12 - step
        2 -> 12 - step to 7
        else -> 7 to 2 + step
    }
}

fun canMove(game: GameState, token: Int): Boolean {
    if (game.dice == 0 || game.winner >= 0) return false

    val position = game.tokens[game.currentPlayer][token]

    return when {
        position == -1 -> game.dice == 6
        position in 0..56 -> position + game.dice <= 57
        else -> false
    }
}

fun moveToken(
    game: GameState,
    token: Int,
    playerCount: Int
): GameState {
    if (!canMove(game, token)) return game

    val player = game.currentPlayer
    val dice = game.dice
    val oldPosition = game.tokens[player][token]

    val newPosition = if (oldPosition == -1) {
        0
    } else {
        oldPosition + dice
    }

    val tokens = game.tokens.map { it.toMutableList() }.toMutableList()
    tokens[player][token] = newPosition

    var captured = false

    if (newPosition in 0..51) {
        val globalPosition = (starts[player] + newPosition) % 52
        val safeSquares = listOf(0, 8, 13, 21, 26, 34, 39, 47)

        if (globalPosition !in safeSquares) {
            for (other in 0 until playerCount) {
                if (other == player) continue

                for (otherToken in 0..3) {
                    val opponentPosition = tokens[other][otherToken]

                    if (
                        opponentPosition in 0..51 &&
                        (starts[other] + opponentPosition) % 52 == globalPosition
                    ) {
                        tokens[other][otherToken] = -1
                        captured = true
                    }
                }
            }
        }
    }

    val won = tokens[player].all { it == 57 }

    val nextPlayer = when {
        won -> player
        dice == 6 || captured -> player
        else -> (player + 1) % playerCount
    }

    val message = when {
        won -> "${names[player]} wins the game!"
        captured -> "${names[player]} captured an opponent!"
        newPosition == 57 -> "${names[player]} reached home!"
        else -> "${names[player]} moved token ${token + 1}."
    }

    return GameState(
        tokens = tokens,
        currentPlayer = nextPlayer,
        dice = 0,
        message = message,
        winner = if (won) player else -1
    )
}
