import java.io.IOException;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.Socket;

/// Bridges Docker's published port to the sync listener inside the sandbox.
public final class GateForward {
  private GateForward() {}

  /// The client and the game both use HTTP, including connections that outlive a request.
  public static void main(String[] args) throws IOException {
    try (var server = new ServerSocket(28742)) {
      while (true) {
        Socket client = server.accept();
        new Thread(() -> serve(client)).start();
      }
    }
  }

  private static void serve(Socket client) {
    try (client; var game = connect()) {
      new Thread(() -> copy(client, game)).start();
      copy(game, client);
    } catch (IOException unavailable) {
      // A readiness probe can arrive before the server opens its listener.
    }
  }

  /// Java may choose either address for the sync mod's loopback listener.
  private static Socket connect() throws IOException {
    try {
      return new Socket("::1", 28741);
    } catch (ConnectException unavailable) {
      return new Socket("127.0.0.1", 28741);
    }
  }

  private static void copy(Socket source, Socket target) {
    try {
      source.getInputStream().transferTo(target.getOutputStream());
      target.shutdownOutput();
    } catch (IOException disconnected) {
      // The other direction closes both sockets when the connection ends.
    }
  }
}
