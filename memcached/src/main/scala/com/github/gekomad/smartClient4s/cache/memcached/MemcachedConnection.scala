package com.github.gekomad.smartClient4s.cache.memcached

import java.io.{BufferedInputStream, BufferedOutputStream, ByteArrayOutputStream, EOFException, IOException}
import java.net.Socket
import java.nio.charset.StandardCharsets.{US_ASCII, UTF_8}

private final class MemcachedConnection(socket: Socket) {
  import MemcachedConnection.Item

  private val input = new BufferedInputStream(socket.getInputStream)
  private val output = new BufferedOutputStream(socket.getOutputStream)
  private val crlf = Array[Byte](13, 10)

  def get(key: String): Option[Item] = {
    send(s"mg $key v c")
    readLine().split(" ").toList match {
      case "EN" :: Nil => None
      case "VA" :: length :: token :: Nil if token.matches("c[0-9]+") =>
        val size = length.toIntOption.filter(_ >= 0).getOrElse(throw new IOException("Invalid Memcached value length"))
        val value = input.readNBytes(size)
        if (value.length != size || input.read() != 13 || input.read() != 10)
          throw new IOException("Truncated Memcached value")
        Some(Item(new String(value, UTF_8), token.drop(1)))
      case response => throw unexpected("get", response.headOption.getOrElse(""))
    }
  }

  def store(key: String, value: String, expiration: Long, condition: String = ""): Boolean = {
    val bytes = value.getBytes(UTF_8)
    writeLine(s"ms $key ${bytes.length} T$expiration$condition")
    output.write(bytes)
    output.write(crlf)
    output.flush()
    mutationResponse("store")
  }

  def delete(key: String, cas: String): Boolean = {
    send(s"md $key C$cas")
    mutationResponse("delete")
  }

  def increment(key: String): Unit = {
    send(s"ma $key N0 J1")
    val response = readLine()
    if (response != "HD") throw unexpected("increment", response)
  }

  private def mutationResponse(operation: String): Boolean = readLine() match {
    case "HD"               => true
    case "NS" | "NF" | "EX" => false
    case response          => throw unexpected(operation, response)
  }

  private def unexpected(operation: String, response: String): IOException =
    new IOException(s"Unexpected Memcached response to $operation: $response")

  private def send(command: String): Unit = {
    writeLine(command)
    output.flush()
  }

  private def writeLine(line: String): Unit = {
    output.write(line.getBytes(US_ASCII))
    output.write(crlf)
  }

  private def readLine(): String = {
    val line = new ByteArrayOutputStream()
    var next = input.read()
    while (next >= 0 && next != 13 && line.size() < 1024) {
      line.write(next)
      next = input.read()
    }
    if (next == -1) throw new EOFException("Memcached closed the connection")
    if (next != 13 || input.read() != 10) throw new IOException("Invalid Memcached response line")
    line.toString(US_ASCII)
  }
}

private object MemcachedConnection {
  final case class Item(value: String, cas: String)
}
