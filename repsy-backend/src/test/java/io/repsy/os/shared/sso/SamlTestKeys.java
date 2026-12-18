/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.repsy.os.shared.sso;

/**
 * Test-only RSA key pairs (PKCS#8 key, self-signed certificate valid until 2126): nothing real
 * trusts them.
 */
public final class SamlTestKeys {

  public static final String IDP_KEY =
      """
      -----BEGIN PRIVATE KEY-----
      MIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSkAgEAAoIBAQCNKLR+7//Dn/Pi
      V8mxl7tmmH/btuD+5nQjH0uiqG0bcwBE3x0wt/9jnOvz08Wn9VIh7GgjVAvCvbvL
      AhX5bmUc2sctJ0LM0ByGXTYb7KKDW5LIxcNDeJy/63mgNW3FRhdg7m1RcbYty5pv
      jkjrE1ZqY7hsq6xkWd7S3E5ZNIZz65Gvc448V8+OFIX2AQT++VnRywYL/XH2no20
      C54xpQUlQxCPPPdFE/+jxZWk17Iv0kMAtucTdrU0y3IUasMIULmUOD28cteC8bB5
      UhY8cUpO4EF6jIlsBw5YvXP6eNHaMv7uupzxStEAgTd4Tt0XDZ+eSgjrj4EXnOaw
      fmRjbCt5AgMBAAECggEANBPg53X+y7ru3MIbkNAUXOkFPtetEY2PKkgI/QUbX8Wh
      Q0d3OvqfF66UpHusT+djek2ALAx9XEboiiCGX+Q5HJigZAm4jNx4sZ+g71Nxr3mw
      4S6I+BL+7ZVf5Vng2ieeR24fWa1Uk3eqzd5WC5gySQTqTPlXHBzF5tBNfX6x3gDu
      DxFIRV9roFz0tCpjd4zlZcY1Pzq3YcIp8sheIiAutkV6V6WYmd3m5r24R81bp2H2
      4Z1qX2p4kziC3d/Cy/J5dFoCMtkPsMMGXBq54Ojaq41fXpZIWDWwRzFka+VwYW1q
      uiWKZfw7z9qQCH3CyOjfKdZ1ogy6vSrCaV3N+qjt2wKBgQDB2wSPbNkAq9dvTNCq
      0rqNcmEPK70U7O970nKdNXmrKQvu9ZkcAH/KqeBVUvQSvb5N576QszFtxNBxd0Nb
      eLNvQYr8gNDMAx+9ndgd7ntGxp8WbgHsObvSp9ELX4CxjNizIXtCHzlYF4xJw1a/
      d24xkfZW5xywEUjsITTJokqlYwKBgQC6aRWXuZOKDyxCINjmYPK4KfL4yFABgsWp
      iwx18HNRvjXizqN3qZUVOLJL8fdoJc0kgmgelxCT6XRrHnUg7pyU/EpTeN7qGgEg
      jFH8HrsqURiqNzLV69t+YrrZxBbCZ5TFg7Yn8gK3AzNCxQneZV3Lal4WdaaT6Y+I
      8zQTW0KgcwKBgQCnDbJUVpx6M5unUi7PxmD024hAppR+n9+QeL5EM3zxvqGF/yc+
      Nj/pyZKEdMPYEqMYR4i08Xa6/UwTO49UGCOo0HaROgC0jkyf/pHq2URqrWcS0SHf
      C7GLywoeHuKsHo/vbf7l8Dpea4x9VFRBEw5msT3zjZ3vLDYHJmZzC+P/uQKBgC/J
      ushfwcwV4bG+O/yrg+3kiy5uI9yPSt8RD4u4rceZ7LSNZujJZ7e+Bi9kA5oGftXK
      PKkC7zQMGFVRxJNBuJCVMPS/Ot5m9j0C3A23TyIlEh6o8fZXdbir1Nz44SDLbx9H
      ic4pw7ppLp4CZ2pFMEtypFY7qQ2oRazFNGd18NmzAoGBAJqSDWceyb4g+HE6NlIZ
      KfpPmHbPE78pJ9DlKKXoWA2wYlEXhcJaC0XQns5tek5FXNFcy2HQfdtn2r+K5cj7
      hvz7K33UJgXFXB/sBYzmcMEimYgZMvhImUm8Gd4M+j7xFXooy1I4gJcleZJrFGT2
      drJeId/PH3nV/YJvvDnvZNiW
      -----END PRIVATE KEY-----
      """;

  public static final String IDP_CERTIFICATE =
      """
      -----BEGIN CERTIFICATE-----
      MIIDIzCCAgugAwIBAgIUDv2Amm7j0Y3Q+RTWM3lk/mBtCXAwDQYJKoZIhvcNAQEL
      BQAwIDEeMBwGA1UEAwwVaWRwLnNhbWwuZXhhbXBsZS50ZXN0MCAXDTI2MTIxNzA5
      NTkwN1oYDzIxMjYxMTIzMDk1OTA3WjAgMR4wHAYDVQQDDBVpZHAuc2FtbC5leGFt
      cGxlLnRlc3QwggEiMA0GCSqGSIb3DQEBAQUAA4IBDwAwggEKAoIBAQCNKLR+7//D
      n/PiV8mxl7tmmH/btuD+5nQjH0uiqG0bcwBE3x0wt/9jnOvz08Wn9VIh7GgjVAvC
      vbvLAhX5bmUc2sctJ0LM0ByGXTYb7KKDW5LIxcNDeJy/63mgNW3FRhdg7m1RcbYt
      y5pvjkjrE1ZqY7hsq6xkWd7S3E5ZNIZz65Gvc448V8+OFIX2AQT++VnRywYL/XH2
      no20C54xpQUlQxCPPPdFE/+jxZWk17Iv0kMAtucTdrU0y3IUasMIULmUOD28cteC
      8bB5UhY8cUpO4EF6jIlsBw5YvXP6eNHaMv7uupzxStEAgTd4Tt0XDZ+eSgjrj4EX
      nOawfmRjbCt5AgMBAAGjUzBRMB0GA1UdDgQWBBSdvhwXFLQYA+fl0sbbypc3otiW
      MDAfBgNVHSMEGDAWgBSdvhwXFLQYA+fl0sbbypc3otiWMDAPBgNVHRMBAf8EBTAD
      AQH/MA0GCSqGSIb3DQEBCwUAA4IBAQCEwMH1sL+rURUyytlULsGgqoa5iNHvZeyd
      I7sGGXE/aBZTrXlyaLPs/F3LV3KtRiYtlVwEmbncr65VutfEWJquhKjsSK9ES7Qn
      w62fBaY2NJD2mih2td+ORTKKb1m946AXSRr/Yv+ANhC43T57YZi+id/fzrrzze+h
      mVaQVz20nSXNUbQmEZyRFc5Hs0DsqExIRm02NYXeNdHN15sLUwHMINuP97zxN046
      MYx3Np2xawq9mudZu5cs200iGYHjoH19zcQHxltoibmlo39e8SBkoA7M8qGlUygz
      4zuKQI+6TaS7uwvMORB8Dyl3VureDz4UHc/Larun6fJTaa063NvH
      -----END CERTIFICATE-----
      """;

  public static final String NEXT_KEY =
      """
      -----BEGIN PRIVATE KEY-----
      MIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSkAgEAAoIBAQDD+buq6JSVSI8o
      flPAzRXYJ14gkDaYhchX/+YvJg3sUWM9b9gr9UcF3Fd2lT9Sw4pEWxNkWiOGFSLG
      o56hhnB6nWlm7Bcb2K8HSG3g3M530ddIjdwnaLIFh3U0sK5kCZ0EE5+Q7IB6WgtS
      09yR2gfWAg5hIs0MC+888wKd3MnNLoI0nZ6e68UJTqBz70t30lUHV+H8ATlV6gdS
      925BF/tq8+O+Xsue5JMGuM45OfLg6Yl2blPvwcFMKuNtvx5953VmeQndptPEg8x3
      5Gbj0TWrKsNAUCdGgIm6ABXHq9TvNqbSwgOSG5uNyDF95c4oeM9Wd0wfk9dOSmQP
      /SpFwmJ7AgMBAAECggEAYJAY7GmVbMlH4Mf+NK3Y6ZzcQGdOv3CL+vBYVzsE+UBR
      CeCmP2KoEDc10XRQs1MuOeg2cegIQPUBIadVbnlzyrbtTI1gBZSLCaeinH2wLlHz
      JgjgRXrM3PSVx9SW2SvzdiLFKP+ffqoHklRaBnPMEKMKusoPBrSKuRl0XJyBwtse
      4zp0V7cwF7tqgE2UFWSCYjaFy3Smvu9mvq7f6pFspot0M0R/qTxRZM3u++uQmWDT
      ATZj+149tbiBIhVcPOGMGZaRIazK+RLf/ss4agE7qHt9MfKJVkknCyWozoT00K3L
      z5GVB5SfJL9pwSt3a2gL9JpmZAe6qEDaMxGTOa4qYQKBgQDoZUvv6u6y3wJ554Ob
      hOsIBeYAz6dXfT8p0HM75ORDKtyPoYL48oqmY23yuMBTQFU5Yx05TlBrJAnAqhLP
      6r8MAj8jDAi2Jb0/5iEhyCstMhHPgI6uFKZDLwl0/LJLaVmECkuR2gLus3VpBkeg
      Q981nM/rA62N6xyYFKlaAV4+rwKBgQDX4XJpRXLw4KtUBhf/9oOKeJMUn7oLCrCX
      ccrDlV2dnRj8yrDdD4K3EddON1yiynUznWfUwhZJaM008hwBT1iq4X5oIgVD6XCC
      eOBKna5L4FKGfpevOSBYdPt67c+OvgCt+2EAyc8+VJRPI0IGAooBAGnOJIIPSy2G
      D3cnGMcr9QKBgHK3pj+dag00FsXUadv4Rgjk2H/oAYQnmGlss6WKPL+HRe9E3CFF
      oPm3tUuOtami5S755TAnn3z0Ajhv++9UwtALv9zuENLRWFVVpV9Gr0GVKMOUg1od
      aWFas8FjCCQ/seeDKYCq7K2mOrwIVI0hU+rkKKKrYx3eRHQyJtL+P+aTAoGBAMqw
      /XhD4biyaYqZshz8+uKfdRFPKyHE5qs7BzL94gjjgJuRP+A++O8kTDA/ILYkO0i8
      CMoldUF1qf6FN7AvLMQ8ti/ViXYLDz0hew3z4LuTIkjvQUIe8/S52YjBEjkmwoKY
      XKqd0Pzn8twe8ZWs+qAYID+R3Z+4aUTO7oQB6relAoGBAMy0j0z6hjqthH6ZRJxK
      yuS+4gC047Pni8UqtFc0NduffgNJJUFk6/Hg6XNYDQNOFPy6GQY5ejZ78/KTycX/
      VznYFdcl+XfYM4JsW2NTvz6StfYMnscsAwXDMKIwg0aCEpnks+iXDfhuuFH/nnEP
      sKCqDkQqlv6+k4hnLO5DzKq3
      -----END PRIVATE KEY-----
      """;

  public static final String NEXT_CERTIFICATE =
      """
      -----BEGIN CERTIFICATE-----
      MIIDJTCCAg2gAwIBAgIUBQkmn8oC02XzjZAN7NW1yIAD77swDQYJKoZIhvcNAQEL
      BQAwITEfMB0GA1UEAwwWbmV4dC5zYW1sLmV4YW1wbGUudGVzdDAgFw0yNjEyMTcw
      OTU5MDhaGA8yMTI2MTEyMzA5NTkwOFowITEfMB0GA1UEAwwWbmV4dC5zYW1sLmV4
      YW1wbGUudGVzdDCCASIwDQYJKoZIhvcNAQEBBQADggEPADCCAQoCggEBAMP5u6ro
      lJVIjyh+U8DNFdgnXiCQNpiFyFf/5i8mDexRYz1v2Cv1RwXcV3aVP1LDikRbE2Ra
      I4YVIsajnqGGcHqdaWbsFxvYrwdIbeDcznfR10iN3CdosgWHdTSwrmQJnQQTn5Ds
      gHpaC1LT3JHaB9YCDmEizQwL7zzzAp3cyc0ugjSdnp7rxQlOoHPvS3fSVQdX4fwB
      OVXqB1L3bkEX+2rz475ey57kkwa4zjk58uDpiXZuU+/BwUwq422/Hn3ndWZ5Cd2m
      08SDzHfkZuPRNasqw0BQJ0aAiboAFcer1O82ptLCA5Ibm43IMX3lzih4z1Z3TB+T
      105KZA/9KkXCYnsCAwEAAaNTMFEwHQYDVR0OBBYEFBt8A3msBkDO5UfXqmTepYxK
      v9FlMB8GA1UdIwQYMBaAFBt8A3msBkDO5UfXqmTepYxKv9FlMA8GA1UdEwEB/wQF
      MAMBAf8wDQYJKoZIhvcNAQELBQADggEBADqm+oeGPqE3hxJtS2+tqKqJ/NU/sWFH
      n80VVeS6j70YVxOq2o4nLf34WhdvAKgTr6hxsYNui6btwJFiQyblB+PX0sma3b2n
      m0xXSR88ssOsvWIuVapJu6UoM/6f+u4abcbeFHGsdsTCxAYd3aRw8eKyathiOWmD
      ReYW7qYHCnJxwM3YUQxx+lsW6oqredZTqnxUrqCojs7JABafvCjKD8ycLcXGOS+x
      ZMV0ORKcHbaR1vHZOd3ZzbK8WIyIstY4GCwc1BehVtbYJexgxsSnuLKbtSj2OKLF
      54mPjIfYmEyIb3zdzZn9d6L+BmmabF+uB4QMHGZekS5Drb+ZZzJh/3g=
      -----END CERTIFICATE-----
      """;

  public static final String OTHER_KEY =
      """
      -----BEGIN PRIVATE KEY-----
      MIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSkAgEAAoIBAQCkR8A4/Afwjgpz
      Zky1sCWvH8aNIGChcrKyRlF0jxPOpwlpmx73kiJqaJrHo7A4Ru/ajwNndtImquJv
      Vx3Y4xIGZT8EDxBuvWuWpFE9oD0Vid6m+PJM29MHGUux6yqXdtBvhbtj4+lOtLU3
      6J+ZnKZRoq3f/BojwWTEi1BwEAfc8HaSQMwQnSGYSqJ95L8R33WPuRCePlPkoXUN
      vRhJhUfKoB9s+itJnEEuedZdIeXElX8Q4t29fk8MjpUWUPDtCtP76kPhFfwYWxU4
      Af/TdwH4YGQZ8NLZFQiwH5lFSVKMj2NDyKWnKg3A0ZUpjRm3o2Mu67Cfwwi/7goH
      Fj6mnaHzAgMBAAECggEAARmlg2j74qDVsa7Azil9iLebqRlLT5MVkeHfrMcPUmYS
      +lz6fANdOj1nsyhfYNkbK4MJ4LKbUK/6fG8AbHhRoa8iGQEpOOlvo+tT/sFcEPdc
      ThD2JA0HoKrXzQhVDJbUNlL82mJN2/2UBk/tnBlAK37KT4KZzp1LP/e3R7DYl9Wv
      rkAeXEFwSlsEuCncFrfDJRSII02DxCTUhgXlQYLtcxJpJgeCHs4oYEMlaX9QvzGp
      HZ/mvJIR0InUxzq4+9BoAbtktgBQbB6znlrugwsVJfWvVKXNwsUObdfKKBNkXdgt
      u2Sg4B0AXYyx1UJ67QAw+FCPSnrmVR7YTITwwZLMmQKBgQDRkfvpVUW7X6Si9Uba
      871ui4TOYxI2MtRyLhQ4Os7mNTthgWYa6FOtzUIbbWB+kbSr994QXTevFpiGOpbY
      7+vEA4tlWflIZz/WlmeKvb9j5hMoll+cVrRO+wuY7zeMlaTim8a9srn+pvl0VEGn
      fRjCHb6Ab2Jiz2kjWaz/bf7kCwKBgQDIrRgkXY0XmVm4Ymyhz/GyEQzCpf90gp2r
      Dz5wh+1KT6goHIpaRfDNshruahxeU9Q4XPXkm1uwlFoyZyEmqnoZg3tdzUQAQZHr
      P3eJzkTkVOR7Ti1ozZxHU8bVizxi2DWVfujX8uBaI4zHcYv3DUTx2O5spsm/TN1u
      Xku/W+BCuQKBgQCx4XJsJDfzCgSJWR2SPS6+BOht8gOEQ3K1k80PyULSfb5wTdAn
      6KkWLdH9y8IKzIwJJ3Oyeh0InWpLDLH7YvHAR63rEgqYXSL/dlxelB4+ogwC+Fgh
      MCsNmuLGJc4FowL4YXa4j1p1/q5gAiBUFMeOBIctJt3gtuIr4jMIAApI7wKBgBDQ
      R+yMFg07IQRM4tMv7A1CVnJcnCmz4+f4MAAXs279e5ZYxdLId2OUn6MIKvZQScCr
      MUMFLUp/M4tzjpiBwhcvJ//0+dSXqdUvDSHzsVv8LOST6UQVrhlf0JIFx3p0qRCs
      gG/PfrKutdXkEpkReIxW46sg0lh/5TGhHvGajhCpAoGBAIn41yJyQwpvrkHg9h6d
      aK1RjrRdte3UpCtMIKHWeb5kdVItwnxlmj4hxt+Us1JBe407fsEwxtLhTbjE67nr
      aul+68kv15KyeU4QCUaMPMEU7dXg4XjDIcPM6u6sEkKCwO8rBZUnEy2ulV4Y2K6A
      doSw3kAgsYLh65e8qlkhcdjf
      -----END PRIVATE KEY-----
      """;

  public static final String OTHER_CERTIFICATE =
      """
      -----BEGIN CERTIFICATE-----
      MIIDJzCCAg+gAwIBAgIUOdYeWFTSXdV9L4pE+qUbbFQ2QQIwDQYJKoZIhvcNAQEL
      BQAwIjEgMB4GA1UEAwwXb3RoZXIuc2FtbC5leGFtcGxlLnRlc3QwIBcNMjYxMjE3
      MDk1OTA3WhgPMjEyNjExMjMwOTU5MDdaMCIxIDAeBgNVBAMMF290aGVyLnNhbWwu
      ZXhhbXBsZS50ZXN0MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEApEfA
      OPwH8I4Kc2ZMtbAlrx/GjSBgoXKyskZRdI8TzqcJaZse95Iiamiax6OwOEbv2o8D
      Z3bSJqrib1cd2OMSBmU/BA8Qbr1rlqRRPaA9FYnepvjyTNvTBxlLsesql3bQb4W7
      Y+PpTrS1N+ifmZymUaKt3/waI8FkxItQcBAH3PB2kkDMEJ0hmEqifeS/Ed91j7kQ
      nj5T5KF1Db0YSYVHyqAfbPorSZxBLnnWXSHlxJV/EOLdvX5PDI6VFlDw7QrT++pD
      4RX8GFsVOAH/03cB+GBkGfDS2RUIsB+ZRUlSjI9jQ8ilpyoNwNGVKY0Zt6NjLuuw
      n8MIv+4KBxY+pp2h8wIDAQABo1MwUTAdBgNVHQ4EFgQUsGQ9TQoHZvU1KtjNBEmJ
      oWiHsXEwHwYDVR0jBBgwFoAUsGQ9TQoHZvU1KtjNBEmJoWiHsXEwDwYDVR0TAQH/
      BAUwAwEB/zANBgkqhkiG9w0BAQsFAAOCAQEARcDOqq7o3wH07gJOr1l6HDNhs1Hn
      39+tgjwS1RznxZIQNltE5thdGxkE8ilNLkxxpJx6pTF4ry3fNjQ6Ru1lWWtgcrgw
      7iABz/310y4Lb08VTTrhQvJiONSwkqU+i7yvjfi9t14T/Td+FRnY/NDjrSdDwIjK
      VVen2ypwtdBIYHJmkZxZsFpSfOARe6SPm2WOJcZ90TSqDsfrE0EFQAQtfeDS5tkW
      LQJy2zZcvR283Ae1VsnxaWVhIsnYEjjvozh+3NWicMFWXADlaLU+CAlmGILLNq+f
      NIyKkj+s+A3C+yzkvx+pQN/V6t0i07tjPu+NvEVzepuPC8q+7akindEuTA==
      -----END CERTIFICATE-----
      """;

  private SamlTestKeys() {}
}
