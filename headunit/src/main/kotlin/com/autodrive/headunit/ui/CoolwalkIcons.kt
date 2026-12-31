package com.autodrive.headunit.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object CoolwalkIcons {

    val Home: ImageVector by lazy {
        vector("Home") {
            path(fill = SolidColor(Color.White)) {
                moveTo(10f, 20f)
                verticalLineTo(14f)
                horizontalLineTo(14f)
                verticalLineTo(20f)
                horizontalLineTo(19f)
                verticalLineTo(12f)
                horizontalLineTo(22f)
                lineTo(12f, 3f)
                lineTo(2f, 12f)
                horizontalLineTo(5f)
                verticalLineTo(20f)
                close()
            }
        }
    }

    val MusicNote: ImageVector by lazy {
        vector("MusicNote") {
            path(fill = SolidColor(Color.White)) {
                moveTo(12f, 3f)
                verticalLineTo(13.55f)
                curveTo(11.41f, 13.21f, 10.73f, 13f, 10f, 13f)
                curveTo(7.79f, 13f, 6f, 14.79f, 6f, 17f)
                curveTo(6f, 19.21f, 7.79f, 21f, 10f, 21f)
                curveTo(12.21f, 21f, 14f, 19.21f, 14f, 17f)
                verticalLineTo(7f)
                horizontalLineTo(18f)
                verticalLineTo(3f)
                close()
            }
        }
    }

    val Navigation: ImageVector by lazy {
        vector("Navigation") {
            path(fill = SolidColor(Color.White)) {
                moveTo(12f, 2f)
                lineTo(4.5f, 20.29f)
                lineTo(5.21f, 21f)
                lineTo(12f, 18f)
                lineTo(18.79f, 21f)
                lineTo(19.5f, 20.29f)
                close()
            }
        }
    }

    val Mic: ImageVector by lazy {
        vector("Mic") {
            path(fill = SolidColor(Color.White)) {
                moveTo(12f, 14f)
                curveTo(13.66f, 14f, 15f, 12.66f, 15f, 11f)
                verticalLineTo(5f)
                curveTo(15f, 3.34f, 13.66f, 2f, 12f, 2f)
                curveTo(10.34f, 2f, 9f, 3.34f, 9f, 5f)
                verticalLineTo(11f)
                curveTo(9f, 12.66f, 10.34f, 14f, 12f, 14f)
                close()
                moveTo(17f, 11f)
                curveTo(17f, 13.76f, 14.76f, 16f, 12f, 16f)
                curveTo(9.24f, 16f, 7f, 13.76f, 7f, 11f)
                horizontalLineTo(5f)
                curveTo(5f, 14.53f, 7.61f, 17.43f, 11f, 17.92f)
                verticalLineTo(21f)
                horizontalLineTo(13f)
                verticalLineTo(17.92f)
                curveTo(16.39f, 17.43f, 19f, 14.53f, 19f, 11f)
                close()
            }
        }
    }

    val Settings: ImageVector by lazy {
        vector("Settings") {
            path(fill = SolidColor(Color.White)) {
                moveTo(19.14f, 12.94f)
                curveTo(19.18f, 12.64f, 19.2f, 12.33f, 19.2f, 12f)
                curveTo(19.2f, 11.68f, 19.18f, 11.36f, 19.13f, 11.06f)
                lineTo(21.16f, 9.48f)
                curveTo(21.34f, 9.34f, 21.39f, 9.07f, 21.28f, 8.87f)
                lineTo(19.36f, 5.55f)
                curveTo(19.24f, 5.33f, 18.99f, 5.26f, 18.77f, 5.33f)
                lineTo(16.38f, 6.29f)
                curveTo(15.88f, 5.91f, 15.35f, 5.59f, 14.76f, 5.35f)
                lineTo(14.4f, 2.81f)
                curveTo(14.36f, 2.57f, 14.16f, 2.4f, 13.92f, 2.4f)
                horizontalLineTo(10.08f)
                curveTo(9.84f, 2.4f, 9.65f, 2.57f, 9.61f, 2.81f)
                lineTo(9.25f, 5.35f)
                curveTo(8.66f, 5.59f, 8.12f, 5.92f, 7.63f, 6.29f)
                lineTo(5.24f, 5.33f)
                curveTo(5.02f, 5.25f, 4.77f, 5.33f, 4.65f, 5.55f)
                lineTo(2.74f, 8.87f)
                curveTo(2.62f, 9.08f, 2.66f, 9.34f, 2.86f, 9.48f)
                lineTo(4.89f, 11.06f)
                curveTo(4.84f, 11.36f, 4.8f, 11.69f, 4.8f, 12f)
                curveTo(4.8f, 12.31f, 4.82f, 12.64f, 4.87f, 12.94f)
                lineTo(2.84f, 14.52f)
                curveTo(2.66f, 14.66f, 2.61f, 14.93f, 2.72f, 15.13f)
                lineTo(4.64f, 18.45f)
                curveTo(4.76f, 18.67f, 5.01f, 18.74f, 5.23f, 18.67f)
                lineTo(7.62f, 17.71f)
                curveTo(8.12f, 18.09f, 8.65f, 18.41f, 9.24f, 18.65f)
                lineTo(9.6f, 21.19f)
                curveTo(9.65f, 21.43f, 9.84f, 21.6f, 10.08f, 21.6f)
                horizontalLineTo(13.92f)
                curveTo(14.16f, 21.6f, 14.36f, 21.43f, 14.39f, 21.19f)
                lineTo(14.75f, 18.65f)
                curveTo(15.34f, 18.41f, 15.88f, 18.09f, 16.37f, 17.71f)
                lineTo(18.76f, 18.67f)
                curveTo(18.98f, 18.75f, 19.23f, 18.67f, 19.35f, 18.45f)
                lineTo(21.27f, 15.13f)
                curveTo(21.39f, 14.91f, 21.34f, 14.66f, 21.15f, 14.52f)
                close()
                moveTo(12f, 15.6f)
                curveTo(10.02f, 15.6f, 8.4f, 13.98f, 8.4f, 12f)
                curveTo(8.4f, 10.02f, 10.02f, 8.4f, 12f, 8.4f)
                curveTo(13.98f, 8.4f, 15.6f, 10.02f, 15.6f, 12f)
                curveTo(15.6f, 13.98f, 13.98f, 15.6f, 12f, 15.6f)
                close()
            }
        }
    }

    val Play: ImageVector by lazy {
        vector("Play") {
            path(fill = SolidColor(Color.White)) {
                moveTo(8f, 5f)
                verticalLineTo(19f)
                lineTo(19f, 12f)
                close()
            }
        }
    }

    val Pause: ImageVector by lazy {
        vector("Pause") {
            path(fill = SolidColor(Color.White)) {
                moveTo(6f, 19f)
                horizontalLineTo(10f)
                verticalLineTo(5f)
                horizontalLineTo(6f)
                close()
                moveTo(14f, 5f)
                verticalLineTo(19f)
                horizontalLineTo(18f)
                verticalLineTo(5f)
                close()
            }
        }
    }

    val SkipPrevious: ImageVector by lazy {
        vector("SkipPrevious") {
            path(fill = SolidColor(Color.White)) {
                moveTo(6f, 6f)
                horizontalLineTo(8f)
                verticalLineTo(18f)
                horizontalLineTo(6f)
                close()
                moveTo(9.5f, 12f)
                lineTo(18f, 18f)
                verticalLineTo(6f)
                close()
            }
        }
    }

    val SkipNext: ImageVector by lazy {
        vector("SkipNext") {
            path(fill = SolidColor(Color.White)) {
                moveTo(6f, 18f)
                lineTo(14.5f, 12f)
                lineTo(6f, 6f)
                close()
                moveTo(16f, 6f)
                verticalLineTo(18f)
                horizontalLineTo(18f)
                verticalLineTo(6f)
                close()
            }
        }
    }

    val HeartFilled: ImageVector by lazy {
        vector("HeartFilled") {
            path(fill = SolidColor(Color.White)) {
                moveTo(12f, 21.35f)
                lineTo(10.55f, 20.03f)
                curveTo(5.4f, 15.36f, 2f, 12.28f, 2f, 8.5f)
                curveTo(2f, 5.42f, 4.42f, 3f, 7.5f, 3f)
                curveTo(9.24f, 3f, 10.91f, 3.81f, 12f, 5.09f)
                curveTo(13.09f, 3.81f, 14.76f, 3f, 16.5f, 3f)
                curveTo(19.58f, 3f, 22f, 5.42f, 22f, 8.5f)
                curveTo(22f, 12.28f, 18.6f, 15.36f, 13.45f, 20.04f)
                close()
            }
        }
    }

    val HeartOutline: ImageVector by lazy {
        vector("HeartOutline") {
            path(fill = SolidColor(Color.White)) {
                moveTo(16.5f, 3f)
                curveTo(14.76f, 3f, 13.09f, 3.81f, 12f, 5.09f)
                curveTo(10.91f, 3.81f, 9.24f, 3f, 7.5f, 3f)
                curveTo(4.42f, 3f, 2f, 5.42f, 2f, 8.5f)
                curveTo(2f, 12.28f, 5.4f, 15.36f, 10.55f, 20.04f)
                lineTo(12f, 21.35f)
                lineTo(13.45f, 20.03f)
                curveTo(18.6f, 15.36f, 22f, 12.28f, 22f, 8.5f)
                curveTo(22f, 5.42f, 19.58f, 3f, 16.5f, 3f)
                close()
                moveTo(12.1f, 18.55f)
                lineTo(12f, 18.65f)
                lineTo(11.9f, 18.55f)
                curveTo(7.14f, 14.24f, 4f, 11.39f, 4f, 8.5f)
                curveTo(4f, 6.5f, 5.5f, 5f, 7.5f, 5f)
                curveTo(9.04f, 5f, 10.54f, 5.99f, 11.07f, 7.36f)
                horizontalLineTo(12.94f)
                curveTo(13.46f, 5.99f, 14.96f, 5f, 16.5f, 5f)
                curveTo(18.5f, 5f, 20f, 6.5f, 20f, 8.5f)
                curveTo(20f, 11.39f, 16.86f, 14.24f, 12.1f, 18.55f)
                close()
            }
        }
    }

    val VolumeDown: ImageVector by lazy {
        vector("VolumeDown") {
            path(fill = SolidColor(Color.White)) {
                moveTo(18.5f, 12f)
                curveTo(18.5f, 10.23f, 17.48f, 8.71f, 16f, 7.97f)
                verticalLineTo(16.02f)
                curveTo(17.48f, 15.29f, 18.5f, 13.77f, 18.5f, 12f)
                close()
                moveTo(5f, 9f)
                verticalLineTo(15f)
                horizontalLineTo(9f)
                lineTo(14f, 20f)
                verticalLineTo(4f)
                lineTo(9f, 9f)
                close()
            }
        }
    }

    val VolumeUp: ImageVector by lazy {
        vector("VolumeUp") {
            path(fill = SolidColor(Color.White)) {
                moveTo(3f, 9f)
                verticalLineTo(15f)
                horizontalLineTo(7f)
                lineTo(12f, 20f)
                verticalLineTo(4f)
                lineTo(7f, 9f)
                close()
                moveTo(16.5f, 12f)
                curveTo(16.5f, 10.23f, 15.48f, 8.71f, 14f, 7.97f)
                verticalLineTo(16.02f)
                curveTo(15.48f, 15.29f, 16.5f, 13.77f, 16.5f, 12f)
                close()
                moveTo(14f, 3.23f)
                verticalLineTo(5.29f)
                curveTo(16.89f, 6.15f, 19f, 8.83f, 19f, 12f)
                curveTo(19f, 15.17f, 16.89f, 17.85f, 14f, 18.71f)
                verticalLineTo(20.77f)
                curveTo(18.01f, 19.86f, 21f, 16.28f, 21f, 12f)
                curveTo(21f, 7.72f, 18.01f, 4.14f, 14f, 3.23f)
                close()
            }
        }
    }

    val SplitScreen: ImageVector by lazy {
        vector("SplitScreen") {
            path(fill = SolidColor(Color.White)) {
                moveTo(3f, 5f)
                horizontalLineTo(11f)
                verticalLineTo(19f)
                horizontalLineTo(3f)
                close()
                moveTo(13f, 5f)
                horizontalLineTo(21f)
                verticalLineTo(19f)
                horizontalLineTo(13f)
                close()
            }
        }
    }

    val Fullscreen: ImageVector by lazy {
        vector("Fullscreen") {
            path(fill = SolidColor(Color.White)) {
                moveTo(7f, 14f)
                horizontalLineTo(5f)
                verticalLineTo(19f)
                horizontalLineTo(10f)
                verticalLineTo(17f)
                horizontalLineTo(7f)
                close()
                moveTo(5f, 10f)
                horizontalLineTo(7f)
                verticalLineTo(7f)
                horizontalLineTo(10f)
                verticalLineTo(5f)
                horizontalLineTo(5f)
                close()
                moveTo(17f, 17f)
                horizontalLineTo(14f)
                verticalLineTo(19f)
                horizontalLineTo(19f)
                verticalLineTo(14f)
                horizontalLineTo(17f)
                close()
                moveTo(14f, 5f)
                verticalLineTo(7f)
                horizontalLineTo(17f)
                verticalLineTo(10f)
                horizontalLineTo(19f)
                verticalLineTo(5f)
                close()
            }
        }
    }

    val BluetoothAudio: ImageVector by lazy {
        vector("BluetoothAudio") {
            path(fill = SolidColor(Color.White)) {
                moveTo(14.24f, 12.01f)
                lineTo(16.56f, 9.69f)
                curveTo(16.95f, 9.3f, 16.95f, 8.67f, 16.56f, 8.28f)
                lineTo(12.28f, 4f)
                curveTo(11.65f, 3.37f, 10.57f, 3.82f, 10.57f, 4.71f)
                verticalLineTo(9.59f)
                lineTo(7.41f, 6.43f)
                curveTo(7.02f, 6.04f, 6.39f, 6.04f, 6f, 6.43f)
                curveTo(5.61f, 6.82f, 5.61f, 7.45f, 6f, 7.84f)
                lineTo(10.16f, 12f)
                lineTo(6f, 16.16f)
                curveTo(5.61f, 16.55f, 5.61f, 17.18f, 6f, 17.57f)
                curveTo(6.39f, 17.96f, 7.02f, 17.96f, 7.41f, 17.57f)
                lineTo(10.57f, 14.41f)
                verticalLineTo(19.29f)
                curveTo(10.57f, 20.18f, 11.65f, 20.63f, 12.28f, 20f)
                lineTo(16.56f, 15.72f)
                curveTo(16.95f, 15.33f, 16.95f, 14.7f, 16.56f, 14.31f)
                lineTo(14.24f, 12.01f)
                close()
                moveTo(12.57f, 7.12f)
                lineTo(14.45f, 9f)
                lineTo(12.57f, 10.88f)
                verticalLineTo(7.12f)
                close()
                moveTo(12.57f, 16.88f)
                verticalLineTo(13.12f)
                lineTo(14.45f, 15f)
                lineTo(12.57f, 16.88f)
                close()
            }
        }
    }

    val Sun: ImageVector by lazy {
        vector("Sun") {
            path(fill = SolidColor(Color.White)) {
                moveTo(12f, 7f)
                curveTo(9.24f, 7f, 7f, 9.24f, 7f, 12f)
                curveTo(7f, 14.76f, 9.24f, 17f, 12f, 17f)
                curveTo(14.76f, 17f, 17f, 14.76f, 17f, 12f)
                curveTo(17f, 9.24f, 14.76f, 7f, 12f, 7f)
                close()
                moveTo(11f, 1f)
                horizontalLineTo(13f)
                verticalLineTo(4f)
                horizontalLineTo(11f)
                close()
                moveTo(11f, 20f)
                horizontalLineTo(13f)
                verticalLineTo(23f)
                horizontalLineTo(11f)
                close()
                moveTo(1f, 11f)
                horizontalLineTo(4f)
                verticalLineTo(13f)
                horizontalLineTo(1f)
                close()
                moveTo(20f, 11f)
                horizontalLineTo(23f)
                verticalLineTo(13f)
                horizontalLineTo(20f)
                close()
                moveTo(4.22f, 5.64f)
                lineTo(5.64f, 4.22f)
                lineTo(7.76f, 6.34f)
                lineTo(6.34f, 7.76f)
                close()
                moveTo(16.24f, 17.66f)
                lineTo(17.66f, 16.24f)
                lineTo(19.78f, 18.36f)
                lineTo(18.36f, 19.78f)
                close()
                moveTo(18.36f, 4.22f)
                lineTo(19.78f, 5.64f)
                lineTo(17.66f, 7.76f)
                lineTo(16.24f, 6.34f)
                close()
                moveTo(6.34f, 16.24f)
                lineTo(7.76f, 17.66f)
                lineTo(5.64f, 19.78f)
                lineTo(4.22f, 18.36f)
                close()
            }
        }
    }

    val Moon: ImageVector by lazy {
        vector("Moon") {
            path(fill = SolidColor(Color.White)) {
                moveTo(12.3f, 4.9f)
                curveTo(10.6f, 7.5f, 11.2f, 11.1f, 13.7f, 12.9f)
                curveTo(15.3f, 14.1f, 17.4f, 14.3f, 19.1f, 13.7f)
                curveTo(18.3f, 17.3f, 15.1f, 20f, 11.2f, 20f)
                curveTo(6.7f, 20f, 3f, 16.3f, 3f, 11.8f)
                curveTo(3f, 7.8f, 5.9f, 4.5f, 9.7f, 3.8f)
                curveTo(10.7f, 3.6f, 11.7f, 4.0f, 12.3f, 4.9f)
                close()
            }
        }
    }

    val WeatherCloud: ImageVector by lazy {
        vector("WeatherCloud") {
            path(fill = SolidColor(Color.White)) {
                moveTo(19.35f, 10.04f)
                curveTo(18.67f, 6.59f, 15.64f, 4f, 12f, 4f)
                curveTo(9.11f, 4f, 6.6f, 5.64f, 5.35f, 8.04f)
                curveTo(2.34f, 8.36f, 0f, 10.91f, 0f, 14f)
                curveTo(0f, 17.31f, 2.69f, 20f, 6f, 20f)
                horizontalLineTo(19f)
                curveTo(21.76f, 20f, 24f, 17.76f, 24f, 15f)
                curveTo(24f, 12.36f, 21.95f, 10.22f, 19.35f, 10.04f)
                close()
            }
        }
    }

    val WeatherRain: ImageVector by lazy {
        vector("WeatherRain") {
            path(fill = SolidColor(Color.White)) {
                moveTo(19.35f, 8.04f)
                curveTo(18.67f, 4.59f, 15.64f, 2f, 12f, 2f)
                curveTo(9.11f, 2f, 6.6f, 3.64f, 5.35f, 6.04f)
                curveTo(2.34f, 6.36f, 0f, 8.91f, 0f, 12f)
                curveTo(0f, 14.76f, 2.24f, 17f, 5f, 17f)
                horizontalLineTo(19f)
                curveTo(21.76f, 17f, 24f, 14.76f, 24f, 12f)
                curveTo(24f, 9.36f, 21.95f, 8.22f, 19.35f, 8.04f)
                close()
                // Raindrops
                moveTo(7.5f, 18.5f)
                lineTo(6.2f, 22f)
                horizontalLineTo(7.9f)
                lineTo(9.2f, 18.5f)
                close()
                moveTo(12.5f, 18.5f)
                lineTo(11.2f, 22f)
                horizontalLineTo(12.9f)
                lineTo(14.2f, 18.5f)
                close()
                moveTo(17.5f, 18.5f)
                lineTo(16.2f, 22f)
                horizontalLineTo(17.9f)
                lineTo(19.2f, 18.5f)
                close()
            }
        }
    }

    val WeatherStorm: ImageVector by lazy {
        vector("WeatherStorm") {
            path(fill = SolidColor(Color.White)) {
                moveTo(19.35f, 8.04f)
                curveTo(18.67f, 4.59f, 15.64f, 2f, 12f, 2f)
                curveTo(9.11f, 2f, 6.6f, 3.64f, 5.35f, 6.04f)
                curveTo(2.34f, 6.36f, 0f, 8.91f, 0f, 12f)
                curveTo(0f, 14.76f, 2.24f, 17f, 5f, 17f)
                horizontalLineTo(19f)
                curveTo(21.76f, 17f, 24f, 14.76f, 24f, 12f)
                curveTo(24f, 9.36f, 21.95f, 8.22f, 19.35f, 8.04f)
                close()
                // Lightning bolt
                moveTo(13f, 17.5f)
                horizontalLineTo(10.5f)
                lineTo(9f, 21f)
                horizontalLineTo(11.5f)
                lineTo(10.5f, 23.5f)
                lineTo(15f, 19.2f)
                horizontalLineTo(12.5f)
                close()
            }
        }
    }

    val WeatherSnow: ImageVector by lazy {
        vector("WeatherSnow") {
            path(fill = SolidColor(Color.White)) {
                moveTo(11f, 2f)
                horizontalLineTo(13f)
                verticalLineTo(22f)
                horizontalLineTo(11f)
                close()
                moveTo(2f, 11f)
                horizontalLineTo(22f)
                verticalLineTo(13f)
                horizontalLineTo(2f)
                close()
                moveTo(4.93f, 6.34f)
                lineTo(6.34f, 4.93f)
                lineTo(19.07f, 17.66f)
                lineTo(17.66f, 19.07f)
                close()
                moveTo(17.66f, 4.93f)
                lineTo(19.07f, 6.34f)
                lineTo(6.34f, 19.07f)
                lineTo(4.93f, 17.66f)
                close()
            }
        }
    }

    val VolumeOff: ImageVector by lazy {
        vector("VolumeOff") {
            path(fill = SolidColor(Color.White)) {
                moveTo(16.5f, 12f)
                curveTo(16.5f, 10.23f, 15.48f, 8.71f, 14f, 7.97f)
                verticalLineTo(10.18f)
                lineTo(16.45f, 12.63f)
                curveTo(16.48f, 12.43f, 16.5f, 12.22f, 16.5f, 12f)
                close()
                moveTo(4.27f, 3f)
                lineTo(3f, 4.27f)
                lineTo(7.73f, 9f)
                horizontalLineTo(3f)
                verticalLineTo(15f)
                horizontalLineTo(7f)
                lineTo(12f, 20f)
                verticalLineTo(13.27f)
                lineTo(16.25f, 17.52f)
                curveTo(15.58f, 18.04f, 14.83f, 18.45f, 14f, 18.7f)
                verticalLineTo(20.77f)
                curveTo(15.38f, 20.45f, 16.63f, 19.81f, 17.69f, 18.95f)
                lineTo(19.73f, 21f)
                lineTo(21f, 19.73f)
                lineTo(12f, 10.73f)
                lineTo(4.27f, 3f)
                close()
                moveTo(12f, 4f)
                lineTo(9.91f, 6.09f)
                lineTo(12f, 8.18f)
                verticalLineTo(4f)
                close()
            }
        }
    }

    val SpeedCamera: ImageVector by lazy {
        vector("SpeedCamera") {
            path(fill = SolidColor(Color.White)) {
                moveTo(9f, 4f)
                lineTo(7.17f, 6f)
                horizontalLineTo(4f)
                curveTo(2.9f, 6f, 2f, 6.9f, 2f, 8f)
                verticalLineTo(18f)
                curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f)
                horizontalLineTo(20f)
                curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f)
                verticalLineTo(8f)
                curveTo(22f, 6.9f, 21.1f, 6f, 20f, 6f)
                horizontalLineTo(16.83f)
                lineTo(15f, 4f)
                horizontalLineTo(9f)
                close()
                moveTo(12f, 17f)
                curveTo(9.79f, 17f, 8f, 15.21f, 8f, 13f)
                curveTo(8f, 10.79f, 9.79f, 9f, 12f, 9f)
                curveTo(14.21f, 9f, 16f, 10.79f, 16f, 13f)
                curveTo(16f, 15.21f, 14.21f, 17f, 12f, 17f)
                close()
            }
        }
    }

    val Layers: ImageVector by lazy {
        vector("Layers") {
            path(fill = SolidColor(Color.White)) {
                moveTo(11.99f, 18.54f)
                lineTo(4.62f, 12.81f)
                lineTo(3f, 14.07f)
                lineTo(12f, 21.07f)
                lineTo(21f, 14.07f)
                lineTo(19.37f, 12.8f)
                lineTo(11.99f, 18.54f)
                close()
                moveTo(12f, 16f)
                lineTo(19.36f, 10.27f)
                lineTo(21f, 9f)
                lineTo(12f, 2f)
                lineTo(3f, 9f)
                lineTo(4.63f, 10.27f)
                lineTo(12f, 16f)
                close()
            }
        }
    }

    val Lyrics: ImageVector by lazy {
        vector("Lyrics") {
            path(fill = SolidColor(Color.White)) {
                moveTo(4f, 6f)
                horizontalLineTo(16f)
                verticalLineTo(8f)
                horizontalLineTo(4f)
                close()
                moveTo(4f, 10f)
                horizontalLineTo(16f)
                verticalLineTo(12f)
                horizontalLineTo(4f)
                close()
                moveTo(4f, 14f)
                horizontalLineTo(11f)
                verticalLineTo(16f)
                horizontalLineTo(4f)
                close()
                moveTo(15f, 14f)
                verticalLineTo(18.55f)
                curveTo(14.68f, 18.4f, 14.35f, 18.3f, 14f, 18.3f)
                curveTo(12.62f, 18.3f, 11.5f, 19.42f, 11.5f, 20.8f)
                curveTo(11.5f, 22.18f, 12.62f, 23.3f, 14f, 23.3f)
                curveTo(15.38f, 23.3f, 16.5f, 22.18f, 16.5f, 20.8f)
                verticalLineTo(16f)
                horizontalLineTo(20f)
                verticalLineTo(14f)
                close()
            }
        }
    }

    private fun vector(
        name: String,
        block: ImageVector.Builder.() -> Unit,
    ): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()
    }
}
