import Foundation
import Testing

final class D: NSObject, URLSessionDataDelegate, @unchecked Sendable {
  var anchors: [SecCertificate] = []
  var identity: SecIdentity?
  func urlSession(_: URLSession, task _: URLSessionTask, willPerformHTTPRedirection r: HTTPURLResponse, newRequest: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
    print("REDIR", r.statusCode)
    completionHandler(nil)
  }
  func urlSession(_: URLSession, didReceive c: URLAuthenticationChallenge, completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
    print("CHALLENGE", c.protectionSpace.authenticationMethod, c.protectionSpace.host, c.protectionSpace.port)
    if c.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust, let t = c.protectionSpace.serverTrust {
      SecTrustSetAnchorCertificates(t, anchors as CFArray)
      var e: CFError?
      if SecTrustEvaluateWithError(t, &e) { completionHandler(.useCredential, URLCredential(trust: t)) } else { print("trust", e as Any); completionHandler(.cancelAuthenticationChallenge, nil) }
    } else if c.protectionSpace.authenticationMethod == NSURLAuthenticationMethodClientCertificate {
      if let identity { completionHandler(.useCredential, URLCredential(identity: identity, certificates: nil, persistence: .none)) } else { completionHandler(.performDefaultHandling, nil) }
    } else { completionHandler(.performDefaultHandling, nil) }
  }
}

@Suite(.serialized) struct SpikeTests {
  @Test func spike() async throws {
    let server = try await LocalServer()
    let names = try await Names()
    let c = URLSessionConfiguration.ephemeral
    c.httpCookieStorage = nil
    c.httpShouldSetCookies = false
    names.apply(c)
    let d = D()
    let s = URLSession(configuration: c, delegate: d, delegateQueue: nil)
    var r = URLRequest(url: URL(string: "http://nas.lan:\(server.port)/api/server/ping?x=1")!)
    r.setValue("a=b; immich_access_token=x", forHTTPHeaderField: "Cookie")
    r.setValue("Basic x", forHTTPHeaderField: "Authorization")
    r.setValue("UA", forHTTPHeaderField: "User-Agent")
    r.setValue("host.example", forHTTPHeaderField: "Host")
    let (data, response) = try await s.data(for: r)
    print(String(decoding: data, as: UTF8.self), response, server.requests, names.asked)
    server["/r"] = { _ in .redirect("http://127.0.0.1:1/x", 307).with("Set-Cookie", "a=1; Path=/").with("Set-Cookie", "b=2; Expires=Wed, 01 Jan 2031 00:00:00 GMT") }
    var p = URLRequest(url: URL(string: "http://nas.lan:\(server.port)/r")!)
    p.httpMethod = "POST"
    p.httpBody = Data("x".utf8)
    let (_, rr) = try await s.data(for: p)
    print((rr as! HTTPURLResponse).statusCode, (rr as! HTTPURLResponse).allHeaderFields, HTTPCookie.cookies(withResponseHeaderFields: (rr as! HTTPURLResponse).allHeaderFields as! [String: String], for: p.url!))
    print("second cookie", try await s.data(for: URLRequest(url: URL(string: "http://nas.lan:\(server.port)/api/server/ping")!)).1.url as Any, server.requests.last!.cookie)
    let id = try TestIdentity.make("server", hosts: ["nas.lan", "localhost"])
    let user = try TestIdentity.make("alice")
    d.anchors = [id.certificate]
    for mode in [true, false] {
      let tls = try await LocalServer(identity: id, requiresClient: mode)
      for with in [false, true, false] {
        d.identity = with ? user.identity : nil
        let s2 = URLSession(configuration: c, delegate: d, delegateQueue: nil)
        do {
          let (x, _) = try await s2.data(from: URL(string: "https://nas.lan:\(tls.port)/api/server/ping")!)
          print("TLS", mode, with, String(decoding: x, as: UTF8.self), tls.requests.last!.certificates)
        } catch { print("TLS", mode, with, (error as NSError).code, (error as? URLError)?.code as Any) }
      }
    }
    d.anchors = []
    let tls = try await LocalServer(identity: id)
    do { _ = try await URLSession(configuration: c, delegate: d, delegateQueue: nil).data(from: URL(string: "https://localhost:\(tls.port)/")!) } catch { print("untrusted", (error as NSError).code, (error as NSError).domain) }
    do { _ = try await URLSession(configuration: c).data(from: URL(string: "https://localhost:\(tls.port)/")!) } catch { print("untrusted2", (error as NSError).code) }
    do { _ = try await URLSession(configuration: c).data(from: URL(string: "https://localhost:\(server.port)/")!) } catch { print("plain at tls", (error as NSError).code) }
    do { _ = try await URLSession(configuration: c).data(from: URL(string: "http://localhost:1/")!) } catch { print("refused", (error as NSError).code) }
    do { _ = try await URLSession(configuration: .ephemeral).data(from: URL(string: "http://doesnotexist.lan/")!) } catch { print("nodns", (error as NSError).code) }
    var pinned = URLRequest(url: URL(string: "http://127.0.0.1:\(server.port)/api/server/ping")!)
    pinned.setValue("photos.example.org", forHTTPHeaderField: "Host")
    _ = try await URLSession(configuration: .ephemeral).data(for: pinned)
    print("pinned host", server.requests.last!["Host"] as Any)
  }
}
