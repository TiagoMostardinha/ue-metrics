{
  description = "ue-metrics dev shell: JDK, Gradle runtime and the Android SDK";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { self, nixpkgs }:
    let
      system = "x86_64-linux";
      pkgs = import nixpkgs {
        inherit system;
        # The Android SDK is unfree and needs its license accepted (accepted by the repo owner).
        config = {
          android_sdk.accept_license = true;
          allowUnfree = true;
        };
      };
      buildToolsVersion = "36.0.0";
      android = pkgs.androidenv.composeAndroidPackages {
        platformVersions = [ "36" ];
        buildToolsVersions = [ buildToolsVersion ];
        includeEmulator = false;
        includeSystemImages = false;
        includeNDK = false;
      };
      sdk = "${android.androidsdk}/libexec/android-sdk";
    in {
      devShells.${system}.default = pkgs.mkShell {
        packages = [ pkgs.jdk21 android.androidsdk android.platform-tools ];
        shellHook = ''
          export JAVA_HOME=${pkgs.jdk21}
          export ANDROID_HOME=${sdk}
          export ANDROID_SDK_ROOT=${sdk}
          # Gradle's downloaded aapt2 is dynamically linked and won't run on NixOS; use the SDK's.
          export GRADLE_OPTS="-Dorg.gradle.project.android.aapt2FromMavenOverride=${sdk}/build-tools/${buildToolsVersion}/aapt2"
        '';
      };
    };
}
