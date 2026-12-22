Two throwaway, self-signed certificates for `DialerTest`, which serves them on loopback only. Nothing trusts
them outside that test. `wrong-name.p12` names `wrong.example.com`. `right-name.p12` names the host the
dialer expects, to show that the same setup is accepted when the name is right. Both were made with `keytool`;
the store password is `fixture`.
