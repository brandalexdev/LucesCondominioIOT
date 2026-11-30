package com.example.lucescondominioiot

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.IOException
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

// Puerto de red (TCP) donde la central espera a los porteros
const val PUERTO_CENTRAL = 5000

// Puerto (TCP) donde el ESP32 espera a la central (teléfono administrador)
const val PUERTO_NODO = 5001

// Clave compartida con el ESP32. DEBE ser igual a CLAVE_NODO del sketch esp32_puente_wifi.ino
const val CLAVE_NODO = "condominio2026"

// Roles de usuario
const val ROL_ADMIN = "admin"
const val ROL_PORTERO = "portero"

// Permiso de Android 17+ para conectarse con otros equipos de la red Wi-Fi
const val PERMISO_RED_LOCAL = "android.permission.ACCESS_LOCAL_NETWORK"

class MainActivity : ComponentActivity() {

    // Pide el permiso de red local al usuario (obligatorio desde Android 17)
    private val pedirPermisoRedLocal =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(this, PERMISO_RED_LOCAL) != PackageManager.PERMISSION_GRANTED
        ) {
            pedirPermisoRedLocal.launch(PERMISO_RED_LOCAL)
        }

        setContent {
            // Puedes cambiar MaterialTheme por el tema de tu proyecto
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    // llamamos a nuestro composable principal
                    AppLucesCondominio()
                }
            }
        }
    }
}

// ==========================================
// COMPOSABLE PRINCIPAL: decide qué pantalla mostrar según el rol
// ==========================================
@Composable
fun AppLucesCondominio() {
    val context = LocalContext.current

    // Base de datos SQLite (se crea una sola vez gracias a remember)
    val baseDatos = remember { BaseDatos(context) }

    // Conexión Wi-Fi del portero con la central
    val cliente = remember { ClienteWifi() }

    // Variables de estado: quién inició sesión y con qué rol
    var usuarioActual by rememberSaveable { mutableStateOf<String?>(null) }
    var rolActual by rememberSaveable { mutableStateOf<String?>(null) }
    var ipCentral by rememberSaveable { mutableStateOf("") }

    val usuario = usuarioActual
    if (usuario == null) {
        // Control de acceso: sin login solo se ve esta pantalla
        PantallaLogin(
            baseDatos = baseDatos,
            cliente = cliente,
            onLoginCorrecto = { nombre, rol, ip ->
                usuarioActual = nombre
                rolActual = rol
                ipCentral = ip
            }
        )
    } else if (rolActual == ROL_ADMIN) {
        PantallaAdmin(
            baseDatos = baseDatos,
            operador = usuario,
            onSalir = { usuarioActual = null; rolActual = null }
        )
    } else {
        PantallaPortero(
            cliente = cliente,
            operador = usuario,
            ipCentral = ipCentral,
            onSalir = { usuarioActual = null; rolActual = null }
        )
    }
}

// ==========================================
// PANTALLA 1: LOGIN
// ==========================================
@Composable
fun PantallaLogin(
    baseDatos: BaseDatos,
    cliente: ClienteWifi,
    onLoginCorrecto: (String, String, String) -> Unit
) {
    val scope = rememberCoroutineScope()

    // Variables de estado: lo que escribe el usuario
    var usuario by remember { mutableStateOf("") }
    var clave by remember { mutableStateOf("") }
    var ip by rememberSaveable { mutableStateOf("") }
    var esCentral by rememberSaveable { mutableStateOf(true) } // true = administrador, false = portero
    var conectando by remember { mutableStateOf(false) }

    // Variable de estado: mensaje para el usuario
    var mensaje by remember { mutableStateOf("Elige el rol de este teléfono e ingresa") }

    // Column organiza los elementos de forma vertical
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // 1. Título
        Text(text = "Alumbrado Condominio IoT", style = MaterialTheme.typography.headlineMedium)
        Text(text = "Acceso seguro por Wi-Fi", style = MaterialTheme.typography.bodyMedium)

        Spacer(modifier = Modifier.height(20.dp))

        // 2. Elegir el rol de este teléfono
        Text(text = "Este teléfono es:", style = MaterialTheme.typography.titleSmall)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable { esCentral = true }
        ) {
            RadioButton(selected = esCentral, onClick = { esCentral = true })
            Text("Central (administrador)")
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable { esCentral = false }
        ) {
            RadioButton(selected = !esCentral, onClick = { esCentral = false })
            Text("Portero")
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 3. Usuario y contraseña
        TextField(
            value = usuario,
            onValueChange = { usuario = it },
            label = { Text("Usuario") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(12.dp))
        TextField(
            value = clave,
            onValueChange = { clave = it },
            label = { Text("Contraseña") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )

        // 4. El portero debe indicar la IP del teléfono central
        if (!esCentral) {
            Spacer(modifier = Modifier.height(12.dp))
            TextField(
                value = ip,
                onValueChange = { ip = it },
                label = { Text("IP de la central (ej: 192.168.1.20)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "La IP aparece en la pantalla del administrador. En el emulador usa 10.0.2.2",
                style = MaterialTheme.typography.bodySmall
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 5. Botón para iniciar sesión
        Button(
            enabled = !conectando,
            onClick = {
                val nombre = usuario.trim()
                if (esCentral) {
                    // El administrador se valida en la base de datos de este teléfono
                    val rol = baseDatos.validarUsuario(nombre, clave)
                    if (rol == null) {
                        mensaje = "Usuario o contraseña incorrectos"
                    } else if (rol != ROL_ADMIN) {
                        mensaje = "Este usuario no es administrador"
                    } else {
                        baseDatos.guardarEvento("Inicio de sesión del administrador ($nombre)")
                        onLoginCorrecto(nombre, ROL_ADMIN, "")
                    }
                } else {
                    // El portero se valida en la central, a través de la red Wi-Fi
                    conectando = true
                    mensaje = "Conectando con la central..."
                    scope.launch {
                        val error = withContext(Dispatchers.IO) {
                            cliente.iniciarSesion(ip.trim(), nombre, clave)
                        }
                        conectando = false
                        if (error == null) onLoginCorrecto(nombre, ROL_PORTERO, ip.trim())
                        else mensaje = error
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (conectando) "Conectando..." else "Iniciar sesión")
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 6. Texto que muestra el mensaje actualizado
        Text(text = mensaje)
    }
}

// ==========================================
// PANTALLA 2: ADMINISTRADOR (teléfono central)
// Ve y controla todo: estado, sensor, porteros conectados, usuarios e historial.
// ==========================================
@Composable
fun PantallaAdmin(baseDatos: BaseDatos, operador: String, onSalir: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val servidor = remember { ServidorWifi() }
    val ipPropia = remember { ipLocal(context) }

    // Conexión Wi-Fi con el nodo real (ESP32 + Arduino UNO)
    val nodo = remember { ClienteNodo() }
    val preferencias = remember { context.getSharedPreferences("config", Context.MODE_PRIVATE) }
    var ipNodo by remember { mutableStateOf(preferencias.getString("ip_nodo", "") ?: "") }
    var nodoConectado by remember { mutableStateOf(false) }
    var conectandoNodo by remember { mutableStateOf(false) }
    var estadoNodo by remember { mutableStateOf("Sin conectar (modo simulación)") }
    var valorLdr by remember { mutableStateOf<Int?>(null) }  // lectura real del LDR (0-1023)

    // Variables de estado de la central
    var estadoServidor by remember { mutableStateOf("Iniciando central...") }
    var modoAuto by remember { mutableStateOf(true) }
    var oscuro by remember { mutableStateOf(false) }          // simula el sensor LDR tapado (sin nodo)
    var lucesEncendidas by remember { mutableStateOf(false) }
    val porteros = remember { mutableStateListOf<String>() }
    val historial = remember { mutableStateListOf<String>().apply { addAll(baseDatos.obtenerHistorial()) } }
    val usuarios = remember { mutableStateListOf<String>().apply { addAll(baseDatos.listarUsuarios()) } }

    // Variables de estado del formulario de usuarios
    var nuevoUsuario by remember { mutableStateOf("") }
    var nuevaClave by remember { mutableStateOf("") }
    var nuevoRol by remember { mutableStateOf(ROL_PORTERO) }
    var mensajeUsuarios by remember { mutableStateOf("") }

    // Guarda un evento en SQLite y refresca la lista en pantalla
    fun registrar(evento: String) {
        baseDatos.guardarEvento(evento)
        historial.clear()
        historial.addAll(baseDatos.obtenerHistorial())
    }

    // Mensaje de estado que se envía a los porteros
    fun trama(): String {
        val luces = if (lucesEncendidas) "ON" else "OFF"
        val modo = if (modoAuto) "AUTO" else "MANUAL $luces"
        val ldr = valorLdr?.let { " | LDR: $it" } ?: ""
        return "[TELEMETRIA] Luces: $luces | Modo: $modo$ldr"
    }

    // Envía el estado actual a todos los porteros conectados
    fun publicarEstado() {
        val linea = trama()
        scope.launch(Dispatchers.IO) { servidor.enviarATodos(linea) }
    }

    // 'A' = automático por sensor LDR, '1' = prender, '0' = apagar
    fun aplicarComando(comando: Char, origen: String) {
        // Con el nodo conectado, la orden va al Arduino (a través del ESP32).
        // El estado se actualiza cuando el Arduino responde con su telemetría.
        if (nodoConectado) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { nodo.enviarLinea(comando.toString()) }
                registrar(
                    if (ok) "$origen: comando '$comando' enviado al nodo ESP32"
                    else "$origen: no se pudo enviar '$comando' al nodo ESP32"
                )
            }
            return
        }

        // Sin nodo: modo simulación (la lógica corre en el teléfono)
        when (comando) {
            'A' -> modoAuto = true
            '1' -> { modoAuto = false; lucesEncendidas = true }
            '0' -> { modoAuto = false; lucesEncendidas = false }
        }
        if (modoAuto) lucesEncendidas = oscuro
        registrar("$origen: comando '$comando' -> luces ${if (lucesEncendidas) "ON" else "OFF"}")
        publicarEstado()
    }

    // Conecta con el ESP32 y se queda escuchando la telemetría del Arduino
    fun conectarNodo() {
        val ip = ipNodo.trim()
        preferencias.edit().putString("ip_nodo", ip).apply()
        conectandoNodo = true
        estadoNodo = "Conectando con $ip..."
        scope.launch {
            val error = withContext(Dispatchers.IO) { nodo.conectar(ip, CLAVE_NODO) }
            conectandoNodo = false
            if (error != null) {
                estadoNodo = error
                return@launch
            }
            nodoConectado = true
            estadoNodo = "Conectado a $ip:$PUERTO_NODO"
            registrar("Nodo ESP32 conectado ($ip)")

            // Cada línea es "[TELEMETRIA] Luces: ON | Modo: AUTO | LDR: 312"
            while (true) {
                val linea = withContext(Dispatchers.IO) { nodo.leerLinea() } ?: break
                if (!linea.startsWith("[TELEMETRIA]")) continue
                val estado = interpretarTrama(linea)
                estado.ldr?.let { valorLdr = it }
                val luces = estado.luces ?: lucesEncendidas
                val auto = estado.modo?.let { it != "MANUAL" } ?: modoAuto

                // Solo se guarda y se avisa a los porteros cuando algo cambia
                if (luces != lucesEncendidas || auto != modoAuto) {
                    lucesEncendidas = luces
                    modoAuto = auto
                    registrar(
                        "Nodo: luces ${if (luces) "ON" else "OFF"} | " +
                                "modo ${if (auto) "AUTO" else "MANUAL"} | LDR ${valorLdr ?: "-"}"
                    )
                    publicarEstado()
                }
            }

            // Se cortó la conexión (o se pulsó "Desconectar")
            nodoConectado = false
            valorLdr = null
            estadoNodo = "Se perdió la conexión con el nodo (modo simulación)"
            registrar("Nodo ESP32 desconectado")
        }
    }

    // Atiende a un portero: primero valida su sesión y luego recibe sus comandos
    suspend fun atenderPortero(conexion: ClienteRemoto) {
        // 1. Inicio de sesión por reto: la contraseña nunca viaja por la red
        val primera = withContext(Dispatchers.IO) { conexion.leerLinea() }
        if (primera == null || !primera.startsWith("LOGIN ")) {
            withContext(Dispatchers.IO) { servidor.quitar(conexion) }
            return
        }
        val nombre = primera.removePrefix("LOGIN ").trim()
        val credenciales = baseDatos.obtenerCredenciales(nombre)
        val salt = credenciales?.salt ?: generarHex(16) // usuario inexistente: salt falso
        val reto = generarHex(16)
        withContext(Dispatchers.IO) { conexion.enviar("RETO $salt $reto") }

        val respuesta = withContext(Dispatchers.IO) { conexion.leerLinea() }?.removePrefix("CLAVE ")?.trim()
        val correcta = credenciales != null && respuesta != null &&
                MessageDigest.isEqual(respuesta.toByteArray(), sha256(reto + credenciales.hash).toByteArray())

        if (!correcta) {
            registrar("Acceso denegado a '$nombre' (credenciales incorrectas)")
            withContext(Dispatchers.IO) {
                conexion.enviar("ERROR Usuario o contraseña incorrectos")
                servidor.quitar(conexion)
            }
            return
        }
        if (credenciales?.rol != ROL_PORTERO) {
            registrar("Acceso denegado a '$nombre' (no es portero)")
            withContext(Dispatchers.IO) {
                conexion.enviar("ERROR Este usuario no tiene rol de portero")
                servidor.quitar(conexion)
            }
            return
        }

        conexion.autenticado = true
        withContext(Dispatchers.IO) {
            conexion.enviar("OK")
            conexion.enviar(trama())
        }
        porteros.add(nombre)
        registrar("Portero $nombre conectado")

        // 2. Comandos: el portero SOLO puede prender (1) o apagar (0)
        while (true) {
            val linea = withContext(Dispatchers.IO) { conexion.leerLinea() } ?: break
            if (linea == "1" || linea == "0") {
                aplicarComando(linea[0], "Portero $nombre")
            } else {
                registrar("Bloqueado: $nombre intentó '$linea' (sin permiso)")
                withContext(Dispatchers.IO) { conexion.enviar("ERROR Sin permiso para esa acción") }
            }
        }

        porteros.remove(nombre)
        withContext(Dispatchers.IO) { servidor.quitar(conexion) }
        registrar("Portero $nombre desconectado")
    }

    // Abre la central y espera porteros mientras esta pantalla esté abierta
    LaunchedEffect(Unit) {
        var abierto = false
        for (intento in 1..3) {
            abierto = withContext(Dispatchers.IO) { servidor.iniciar() }
            if (abierto) break
            delay(700)
        }
        if (!abierto) {
            estadoServidor = "No se pudo abrir el puerto $PUERTO_CENTRAL"
            return@LaunchedEffect
        }
        estadoServidor = "Central activa"
        registrar("Central iniciada en $ipPropia:$PUERTO_CENTRAL")

        while (true) {
            val conexion = withContext(Dispatchers.IO) { servidor.esperarCliente() } ?: break
            launch { atenderPortero(conexion) }
        }
    }

    // Si ya hay una IP guardada del ESP32, intenta conectarse al abrir el panel
    LaunchedEffect(Unit) {
        if (ipNodo.isNotBlank()) conectarNodo()
    }

    // Al salir de esta pantalla se cierran la central y la conexión con el nodo
    DisposableEffect(Unit) {
        onDispose {
            Thread {
                servidor.cerrar()
                nodo.desconectar()
            }.start()
        }
    }

    // LazyColumn permite hacer scroll por todo el panel
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Cabecera
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Administrador: $operador", style = MaterialTheme.typography.titleMedium)
                Button(
                    onClick = {
                        registrar("Cierre de sesión del administrador ($operador)")
                        onSalir()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))
                ) {
                    Text("Salir")
                }
            }
        }

        // 2. Datos de la central Wi-Fi
        item {
            TarjetaInfo(
                titulo = "Central Wi-Fi · $estadoServidor",
                contenido = "IP para los porteros: $ipPropia (puerto $PUERTO_CENTRAL)\n" +
                        "Porteros conectados: " + (if (porteros.isEmpty()) "ninguno" else porteros.joinToString(", "))
            )
        }

        // 3. Nodo IoT real: ESP32 (Wi-Fi) + Arduino UNO (LDR y relé)
        item {
            TarjetaInfo(
                titulo = "Nodo ESP32 + Arduino",
                contenido = estadoNodo,
                colorFondo = if (nodoConectado) Color(0xFFE8F5E9) else Color(0xFFFFF3E0)
            )
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextField(
                    value = ipNodo,
                    onValueChange = { ipNodo = it },
                    label = { Text("IP del ESP32") },
                    singleLine = true,
                    enabled = !nodoConectado && !conectandoNodo,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f)
                )
                if (nodoConectado) {
                    OutlinedButton(onClick = { Thread { nodo.desconectar() }.start() }) {
                        Text("Desconectar")
                    }
                } else {
                    Button(onClick = { conectarNodo() }, enabled = !conectandoNodo) {
                        Text(if (conectandoNodo) "..." else "Conectar")
                    }
                }
            }
        }

        // 4. Estado de las luces
        item {
            TarjetaInfo(
                titulo = "Luces del condominio",
                contenido = if (lucesEncendidas) "ENCENDIDAS" else "APAGADAS",
                colorFondo = if (lucesEncendidas) Color(0xFFFFF8E1) else Color(0xFFE8EAF6)
            )
        }
        item {
            TarjetaInfo(
                titulo = "Modo de operación",
                contenido = if (modoAuto) "AUTOMÁTICO (Sensor LDR)" else "MANUAL"
            )
        }

        // 5. Sensor LDR: valor real si hay nodo, interruptor de simulación si no
        if (nodoConectado) item {
            TarjetaInfo(
                titulo = "Sensor LDR (Arduino)",
                contenido = valorLdr?.let { "Lectura: $it / 1023" } ?: "Esperando lectura..."
            )
        } else item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Simular LDR tapado (está oscuro)")
                Switch(
                    checked = oscuro,
                    onCheckedChange = {
                        oscuro = it
                        if (modoAuto) {
                            lucesEncendidas = it
                            registrar("Sensor LDR: ${if (it) "oscuro" else "luz"} -> luces ${if (it) "ON" else "OFF"}")
                            publicarEstado()
                        }
                    }
                )
            }
        }

        // 6. Control total del administrador
        item {
            Button(onClick = { aplicarComando('A', "Admin") }, modifier = Modifier.fillMaxWidth()) {
                Text("Modo automático - sensor LDR")
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { aplicarComando('1', "Admin") }, modifier = Modifier.weight(1f)) {
                    Text("Prender")
                }
                Button(onClick = { aplicarComando('0', "Admin") }, modifier = Modifier.weight(1f)) {
                    Text("Apagar")
                }
            }
        }

        // 7. Gestión de usuarios (solo el administrador puede crear usuarios)
        item {
            Text(text = "Usuarios", style = MaterialTheme.typography.titleMedium)
            Text(text = usuarios.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
        }
        item {
            TextField(
                value = nuevoUsuario,
                onValueChange = { nuevoUsuario = it },
                label = { Text("Nuevo usuario") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            TextField(
                value = nuevaClave,
                onValueChange = { nuevaClave = it },
                label = { Text("Contraseña") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = nuevoRol == ROL_PORTERO, onClick = { nuevoRol = ROL_PORTERO })
                Text("Portero", modifier = Modifier.clickable { nuevoRol = ROL_PORTERO })
                Spacer(modifier = Modifier.width(16.dp))
                RadioButton(selected = nuevoRol == ROL_ADMIN, onClick = { nuevoRol = ROL_ADMIN })
                Text("Administrador", modifier = Modifier.clickable { nuevoRol = ROL_ADMIN })
            }
        }
        item {
            OutlinedButton(
                onClick = {
                    val nombre = nuevoUsuario.trim()
                    mensajeUsuarios = when {
                        nombre.length < 3 || nuevaClave.length < 4 ->
                            "Usuario mín. 3 caracteres y contraseña mín. 4"
                        baseDatos.registrarUsuario(nombre, nuevaClave, nuevoRol) -> {
                            registrar("Usuario creado: $nombre ($nuevoRol)")
                            usuarios.clear()
                            usuarios.addAll(baseDatos.listarUsuarios())
                            nuevoUsuario = ""
                            nuevaClave = ""
                            "Usuario \"$nombre\" creado como $nuevoRol"
                        }
                        else -> "Ese usuario ya existe"
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Crear usuario")
            }
            if (mensajeUsuarios.isNotEmpty()) Text(text = mensajeUsuarios)
        }

        // 8. Historial guardado en SQLite
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "Historial (SQLite)", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = {
                    baseDatos.limpiarHistorial()
                    historial.clear()
                }) {
                    Text("Limpiar")
                }
            }
        }
        items(historial) { evento ->
            Text(text = evento, style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
        }
    }
}

// ==========================================
// PANTALLA 3: PORTERO (segundo teléfono)
// Solo puede ver el estado y prender o apagar las luces.
// ==========================================
@Composable
fun PantallaPortero(cliente: ClienteWifi, operador: String, ipCentral: String, onSalir: () -> Unit) {
    val scope = rememberCoroutineScope()

    // Variables de estado del portero
    var conectado by remember { mutableStateOf(true) }
    var lucesEncendidas by remember { mutableStateOf<Boolean?>(null) }
    var modo by remember { mutableStateOf("Esperando datos...") }
    var mensaje by remember { mutableStateOf("") }

    // Escucha los mensajes que envía la central mientras esta pantalla esté abierta
    LaunchedEffect(Unit) {
        while (true) {
            val linea = withContext(Dispatchers.IO) { cliente.leerLinea() } ?: break
            if (linea.startsWith("ERROR")) {
                mensaje = linea.removePrefix("ERROR").trim()
            } else {
                val estado = interpretarTrama(linea)
                estado.luces?.let { lucesEncendidas = it }
                estado.modo?.let { modo = it }
            }
        }
        conectado = false
        mensaje = "Se perdió la conexión con la central"
    }

    // Envía '1' (prender) o '0' (apagar) a la central
    fun enviarComando(comando: Char) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { cliente.enviarLinea(comando.toString()) }
            mensaje = if (ok) "Orden enviada: ${if (comando == '1') "prender" else "apagar"}"
            else "No se pudo enviar la orden"
        }
    }

    fun salir() {
        Thread { cliente.desconectar() }.start()
        onSalir()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Cabecera
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = "Portero: $operador", style = MaterialTheme.typography.titleMedium)
            Button(
                onClick = { salir() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))
            ) {
                Text("Salir")
            }
        }
        Text(
            text = if (conectado) "Conectado a la central $ipCentral" else "Desconectado de la central",
            color = if (conectado) Color(0xFF2E7D32) else Color(0xFFE65100)
        )

        // 2. Estado actual
        TarjetaInfo(
            titulo = "Luces del condominio",
            contenido = when (lucesEncendidas) {
                true -> "ENCENDIDAS"
                false -> "APAGADAS"
                null -> "Esperando datos..."
            },
            colorFondo = if (lucesEncendidas == true) Color(0xFFFFF8E1) else Color(0xFFE8EAF6)
        )
        TarjetaInfo(titulo = "Modo de operación", contenido = modo)

        // 3. Los únicos controles del portero
        Button(
            onClick = { enviarComando('1') },
            enabled = conectado,
            modifier = Modifier.fillMaxWidth().height(64.dp)
        ) {
            Text("PRENDER LUCES")
        }
        Button(
            onClick = { enviarComando('0') },
            enabled = conectado,
            modifier = Modifier.fillMaxWidth().height(64.dp)
        ) {
            Text("APAGAR LUCES")
        }

        // 4. Mensaje de resultado
        if (mensaje.isNotEmpty()) Text(text = mensaje)

        if (!conectado) {
            OutlinedButton(onClick = { salir() }, modifier = Modifier.fillMaxWidth()) {
                Text("Volver al inicio de sesión")
            }
        }
    }
}

// Tarjeta reutilizable (igual que ExerciseCard de la práctica)
@Composable
fun TarjetaInfo(titulo: String, contenido: String, colorFondo: Color = Color(0xFFE8EAF6)) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(containerColor = colorFondo)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(text = titulo, style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = contenido, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

// ==========================================
// FUNCIONES Y CLASES DE APOYO
// ==========================================

// Estado que se obtiene de un mensaje de la central (null = no cambia)
data class EstadoLuces(val luces: Boolean?, val modo: String?, val ldr: Int? = null)

// Lee mensajes como "[TELEMETRIA] Luces: ON | Modo: AUTO | LDR: 312"
fun interpretarTrama(trama: String): EstadoLuces {
    val texto = trama.uppercase()
    val luces = when {
        "LUCES: ON" in texto -> true
        "LUCES: OFF" in texto -> false
        else -> null
    }
    val modo = when {
        "MANUAL" in texto -> "MANUAL"
        "AUTO" in texto -> "AUTOMÁTICO (Sensor LDR)"
        else -> null
    }
    val ldr = Regex("LDR:\\s*(\\d+)").find(texto)?.groupValues?.get(1)?.toIntOrNull()
    return EstadoLuces(luces, modo, ldr)
}

// SHA-256 en texto hexadecimal
fun sha256(texto: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(texto.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

// Valor aleatorio seguro en hexadecimal (para salt y retos)
fun generarHex(bytes: Int): String {
    val datos = ByteArray(bytes)
    SecureRandom().nextBytes(datos)
    return datos.joinToString("") { "%02x".format(it) }
}

// IP de este teléfono en la red Wi-Fi
fun ipLocal(context: Context): String {
    val conectividad = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val propiedades = conectividad.getLinkProperties(conectividad.activeNetwork) ?: return "sin red"
    return propiedades.linkAddresses
        .map { it.address }
        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        ?.hostAddress ?: "sin red"
}

// PORTERO: conexión Wi-Fi con la central
class ClienteWifi {
    @Volatile private var socket: Socket? = null
    @Volatile private var lector: BufferedReader? = null
    @Volatile private var escritor: PrintWriter? = null

    // Conecta con la central e inicia sesión por reto.
    // Devuelve null si todo salió bien, o el mensaje de error.
    fun iniciarSesion(ip: String, usuario: String, clave: String): String? {
        if (ip.isBlank()) return "Escribe la IP de la central"
        desconectar()
        return try {
            val nuevoSocket = Socket()
            nuevoSocket.connect(InetSocketAddress(ip, PUERTO_CENTRAL), 4000)
            nuevoSocket.soTimeout = 8000 // máximo de espera durante el login
            socket = nuevoSocket
            lector = nuevoSocket.getInputStream().bufferedReader()
            escritor = PrintWriter(OutputStreamWriter(nuevoSocket.getOutputStream(), Charsets.UTF_8), true)

            enviarLinea("LOGIN $usuario")
            val partes = leerLinea()?.split(" ") ?: return fallar("La central no respondió")
            if (partes.size != 3 || partes[0] != "RETO") return fallar("Respuesta inválida de la central")

            // Se envía SHA-256(reto + SHA-256(salt + clave)): la contraseña nunca viaja
            val salt = partes[1]
            val reto = partes[2]
            enviarLinea("CLAVE " + sha256(reto + sha256(salt + clave)))

            val resultado = leerLinea() ?: return fallar("La central cerró la conexión")
            if (resultado != "OK") return fallar(resultado.removePrefix("ERROR").trim())

            nuevoSocket.soTimeout = 0 // ya con sesión, espera sin límite
            null
        } catch (e: IOException) {
            fallar("No se pudo conectar con $ip. Revisa la IP y que la central esté abierta")
        }
    }

    private fun fallar(mensaje: String): String {
        desconectar()
        return mensaje
    }

    fun enviarLinea(linea: String): Boolean {
        val salida = escritor ?: return false
        salida.println(linea)
        return !salida.checkError()
    }

    // Espera hasta recibir una línea. Devuelve null si la conexión se cerró.
    fun leerLinea(): String? = try {
        lector?.readLine()?.trim()
    } catch (e: IOException) {
        null
    }

    fun desconectar() {
        try {
            socket?.close()
        } catch (e: IOException) {
            // ya estaba cerrado
        }
        socket = null
        lector = null
        escritor = null
    }
}

// CENTRAL: conexión Wi-Fi con el nodo ESP32 (que a su vez habla con el Arduino UNO)
class ClienteNodo {
    @Volatile private var socket: Socket? = null
    @Volatile private var lector: BufferedReader? = null
    @Volatile private var escritor: PrintWriter? = null

    // Conecta con el ESP32 y se autentica por reto con la clave compartida.
    // Devuelve null si todo salió bien, o el mensaje de error.
    fun conectar(ip: String, clave: String): String? {
        if (ip.isBlank()) return "Escribe la IP del ESP32 (aparece en su Monitor Serie)"
        desconectar()
        return try {
            val nuevoSocket = Socket()
            nuevoSocket.connect(InetSocketAddress(ip, PUERTO_NODO), 4000)
            nuevoSocket.soTimeout = 8000
            socket = nuevoSocket
            lector = nuevoSocket.getInputStream().bufferedReader()
            escritor = PrintWriter(OutputStreamWriter(nuevoSocket.getOutputStream(), Charsets.UTF_8), true)

            // 1. El ESP32 envía "RETO <hex>"
            val partes = leerLinea()?.split(" ") ?: return fallar("El ESP32 no respondió")
            if (partes.size != 2 || partes[0] != "RETO") return fallar("Respuesta inválida del ESP32")

            // 2. Se responde SHA-256(reto + clave): la clave nunca viaja por la red
            enviarLinea("CLAVE " + sha256(partes[1] + clave))

            // 3. El ESP32 contesta "OK" o "ERROR ..."
            val resultado = leerLinea() ?: return fallar("El ESP32 cerró la conexión")
            if (resultado != "OK") return fallar(resultado.removePrefix("ERROR").trim())

            // El Arduino envía telemetría cada 2 s: 10 s sin datos = nodo caído
            nuevoSocket.soTimeout = 10000
            null
        } catch (e: IOException) {
            fallar("No se pudo conectar con el ESP32 en $ip:$PUERTO_NODO")
        }
    }

    private fun fallar(mensaje: String): String {
        desconectar()
        return mensaje
    }

    fun enviarLinea(linea: String): Boolean {
        val salida = escritor ?: return false
        salida.println(linea)
        return !salida.checkError()
    }

    // Devuelve null si la conexión se cerró o pasaron 10 s sin datos
    fun leerLinea(): String? = try {
        lector?.readLine()?.trim()
    } catch (e: IOException) {
        null
    }

    fun desconectar() {
        try {
            socket?.close()
        } catch (e: IOException) {
            // ya estaba cerrado
        }
        socket = null
        lector = null
        escritor = null
    }
}

// CENTRAL: un portero conectado
class ClienteRemoto(private val socket: Socket) {
    private val lector = socket.getInputStream().bufferedReader()
    private val escritor = PrintWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8), true)

    @Volatile var autenticado = false

    fun leerLinea(): String? = try {
        lector.readLine()?.trim()
    } catch (e: IOException) {
        null
    }

    @Synchronized
    fun enviar(linea: String) {
        escritor.println(linea)
    }

    fun cerrar() {
        try {
            socket.close()
        } catch (e: IOException) {
            // ya estaba cerrado
        }
    }
}

// CENTRAL: servidor Wi-Fi que recibe a los porteros
class ServidorWifi {
    @Volatile private var servidor: ServerSocket? = null
    private val conectados = CopyOnWriteArrayList<ClienteRemoto>()

    fun iniciar(): Boolean = try {
        servidor = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(PUERTO_CENTRAL))
        }
        true
    } catch (e: IOException) {
        false
    }

    // Se queda esperando hasta que un portero se conecte
    fun esperarCliente(): ClienteRemoto? = try {
        val socket = servidor?.accept()
        if (socket == null) null else ClienteRemoto(socket).also { conectados.add(it) }
    } catch (e: IOException) {
        null
    }

    // Solo reciben el estado los porteros que iniciaron sesión
    fun enviarATodos(linea: String) {
        conectados.filter { it.autenticado }.forEach { it.enviar(linea) }
    }

    fun quitar(conexion: ClienteRemoto) {
        conectados.remove(conexion)
        conexion.cerrar()
    }

    fun cerrar() {
        try {
            servidor?.close()
        } catch (e: IOException) {
            // ya estaba cerrado
        }
        servidor = null
        conectados.forEach { it.cerrar() }
        conectados.clear()
    }
}

// Datos de acceso guardados de un usuario
data class Credenciales(val salt: String, val hash: String, val rol: String)

// Base de datos SQLite: usuarios con rol (contraseñas cifradas) e historial de eventos
class BaseDatos(context: Context) : SQLiteOpenHelper(context, "CondominioIoT.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE usuarios (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "username TEXT UNIQUE NOT NULL, " +
                    "salt TEXT NOT NULL, " +
                    "password_hash TEXT NOT NULL, " +
                    "rol TEXT NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE telemetria (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "fecha_hora TEXT NOT NULL, " +
                    "evento TEXT NOT NULL)"
        )
        // Usuarios por defecto: admin / 1234 y portero / 1234
        insertarUsuario(db, "admin", "1234", ROL_ADMIN)
        insertarUsuario(db, "portero", "1234", ROL_PORTERO)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS usuarios")
        db.execSQL("DROP TABLE IF EXISTS telemetria")
        onCreate(db)
    }

    fun registrarUsuario(usuario: String, clave: String, rol: String): Boolean =
        insertarUsuario(writableDatabase, usuario, clave, rol)

    // Consulta parametrizada (?) para evitar inyección SQL
    fun obtenerCredenciales(usuario: String): Credenciales? {
        readableDatabase.rawQuery(
            "SELECT salt, password_hash, rol FROM usuarios WHERE username = ?",
            arrayOf(usuario)
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return Credenciales(cursor.getString(0), cursor.getString(1), cursor.getString(2))
        }
    }

    // Devuelve el rol si la clave es correcta, o null si no lo es
    fun validarUsuario(usuario: String, clave: String): String? {
        val datos = obtenerCredenciales(usuario) ?: return null
        val correcta = MessageDigest.isEqual(
            sha256(datos.salt + clave).toByteArray(),
            datos.hash.toByteArray()
        )
        return if (correcta) datos.rol else null
    }

    fun listarUsuarios(): List<String> {
        val lista = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT username, rol FROM usuarios ORDER BY rol, username", null).use { cursor ->
            while (cursor.moveToNext()) {
                lista.add("${cursor.getString(0)} (${cursor.getString(1)})")
            }
        }
        return lista
    }

    // Salt aleatorio por usuario + SHA-256: la contraseña nunca se guarda en texto plano (ISO 27400)
    private fun insertarUsuario(db: SQLiteDatabase, usuario: String, clave: String, rol: String): Boolean {
        val salt = generarHex(16)
        val valores = ContentValues().apply {
            put("username", usuario)
            put("salt", salt)
            put("password_hash", sha256(salt + clave))
            put("rol", rol)
        }
        return db.insert("usuarios", null, valores) != -1L
    }

    fun guardarEvento(evento: String) {
        println("[LOG] $evento") // También aparece en Logcat
        val fecha = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date())
        val valores = ContentValues().apply {
            put("fecha_hora", fecha)
            put("evento", evento)
        }
        writableDatabase.insert("telemetria", null, valores)
    }

    fun obtenerHistorial(): List<String> {
        val lista = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT fecha_hora, evento FROM telemetria ORDER BY id DESC LIMIT 50",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                lista.add("[${cursor.getString(0)}] ${cursor.getString(1)}")
            }
        }
        return lista
    }

    fun limpiarHistorial() {
        writableDatabase.delete("telemetria", null, null)
    }
}
