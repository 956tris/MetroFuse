from pathlib import Path, PurePosixPath
import argparse
import json
import re
import stat
import subprocess
import tempfile
import uuid
import xml.etree.ElementTree as ET
from zipfile import ZipFile

UPGRADE_CODE = uuid.UUID("9d3d24f8-bda8-4c47-a7f7-916cdb2e8385")
NAMESPACE = "http://wixtoolset.org/schemas/v4/wxs"
PRODUCT_KEY = r"Software\MetroFuse\WindowsInstaller"


def wix_id(prefix, path):
    return prefix + uuid.uuid5(UPGRADE_CODE, path.casefold()).hex


def extract_payload(archive_path, destination):
    with ZipFile(archive_path) as archive:
        manifest = json.loads(archive.read("install-manifest.json"))
        if (
            manifest.get("appId") not in {"com.metrolist.desktop", "com.metrofuse.desktop"}
            or manifest.get("platform") != "windows"
            or manifest.get("architecture") != "x86_64"
            or manifest.get("launcher") != "MetroFuse.exe"
        ):
            raise ValueError("Expected a MetroFuse Windows x64 distribution")
        version = manifest.get("version")
        if not isinstance(version, str) or not re.fullmatch(r"\d+\.\d+\.\d+", version):
            raise ValueError("Expected a three-part MSI product version")
        if any(int(part) > limit for part, limit in zip(version.split("."), (255, 255, 65535))):
            raise ValueError("Version exceeds MSI limits")
        names = set()
        for member in archive.infolist():
            name = member.filename
            path = PurePosixPath(name)
            key = str(path).casefold()
            if (
                path.is_absolute()
                or ".." in path.parts
                or "\\" in name
                or ":" in name
                or stat.S_ISLNK(member.external_attr >> 16)
                or key in names
                or not path.parts
                or path.parts[0] not in {"MetroFuse.exe", "app", "runtime", "install-manifest.json"}
            ):
                raise ValueError(f"Unexpected archive entry: {name}")
            names.add(key)
        archive.extractall(destination)
    for required in ("MetroFuse.exe", "app/MetroFuse.cfg", "runtime/bin/server/jvm.dll"):
        if not (destination / required).is_file():
            raise ValueError(f"Incomplete launcher payload: {required}")
    return version


def add_completion_dialog(package):
    ui = ET.SubElement(package, "UI")
    ET.SubElement(ui, "TextStyle", Id="MetroFuseBody", FaceName="Segoe UI", Size="9")
    ET.SubElement(ui, "TextStyle", Id="MetroFuseHeading", FaceName="Segoe UI", Size="14", Bold="yes")
    ET.SubElement(package, "Property", Id="DefaultUIFont", Value="MetroFuseBody")
    dialog = ET.SubElement(
        ui, "Dialog", Id="MetroFuseInstalled", Width="330", Height="135",
        Title="MetroFuse Setup", NoMinimize="yes",
    )
    ET.SubElement(
        dialog, "Control", Id="Heading", Type="Text", X="16", Y="15", Width="298", Height="24",
        Text=r"{\MetroFuseHeading}MetroFuse was installed successfully",
    )
    ET.SubElement(
        dialog, "Control", Id="Message", Type="Text", X="16", Y="48", Width="298", Height="38",
        Text="Open MetroFuse using the shortcut on your Desktop or in the Start menu.",
    )
    finish = ET.SubElement(
        dialog, "Control", Id="Finish", Type="PushButton", X="257", Y="106", Width="57", Height="17",
        Default="yes", Cancel="yes", Text="Finish",
    )
    ET.SubElement(finish, "Publish", Event="EndDialog", Value="Return", Condition="1")
    sequence = ET.SubElement(package, "InstallUISequence")
    ET.SubElement(sequence, "ExecuteAction", Sequence="1300")
    ET.SubElement(sequence, "Show", Dialog="MetroFuseInstalled", OnExit="success", Condition="NOT Installed")


def create_wix_source(payload, version):
    root = ET.Element("Wix", xmlns=NAMESPACE)
    package = ET.SubElement(
        root, "Package", Name="MetroFuse", Manufacturer="MetroFuse",
        Version=version, Scope="perUser", UpgradeCode=str(UPGRADE_CODE),
        InstallerVersion="500", Compressed="yes",
    )
    ET.SubElement(
        package, "MajorUpgrade", Schedule="afterInstallInitialize",
        AllowSameVersionUpgrades="yes",
        DowngradeErrorMessage="A newer MetroFuse installer is already installed.",
    )
    ET.SubElement(package, "MediaTemplate", EmbedCab="yes", CompressionLevel="high")
    ET.SubElement(package, "Icon", Id="MetroFuse.exe", SourceFile=str(payload / "MetroFuse.exe"))
    ET.SubElement(package, "Property", Id="ARPPRODUCTICON", Value="MetroFuse.exe")
    ET.SubElement(
        package, "SetProperty", Id="ARPINSTALLLOCATION", Value="[INSTALLFOLDER]",
        After="CostFinalize", Sequence="execute",
    )
    # Maintenance must use the same locations even if the caller overrode
    # an MSI directory or Windows later changed a shell folder location.
    for directory in ("INSTALLFOLDER", "METROFUSEDESKTOP", "METROFUSESTARTMENU"):
        prop = ET.SubElement(package, "Property", Id=directory, Secure="yes")
        ET.SubElement(
            prop, "RegistrySearch", Id="Find_" + directory, Root="HKCU",
            Key=PRODUCT_KEY, Name=directory, Type="raw",
        )
    local = ET.SubElement(package, "StandardDirectory", Id="LocalAppDataFolder")
    programs = ET.SubElement(local, "Directory", Id="LOCALPROGRAMS", Name="Programs")
    folder = ET.SubElement(programs, "Directory", Id="INSTALLFOLDER", Name="MetroFuse")
    feature = ET.SubElement(package, "Feature", Id="MetroFuse", Title="MetroFuse", Level="1")

    registration = ET.SubElement(folder, "Component", Id="InstallDirectoryRegistration", Guid="*")
    ET.SubElement(
        registration, "RegistryValue", Root="HKCU", Key=PRODUCT_KEY, Name="INSTALLFOLDER",
        Value="[INSTALLFOLDER]", Type="string", KeyPath="yes",
    )
    ET.SubElement(feature, "ComponentRef", Id="InstallDirectoryRegistration")

    directories = {Path("."): folder}
    cleanup = set()
    for file in sorted(p for p in payload.rglob("*") if p.is_file()):
        relative = file.relative_to(payload)
        for parent in reversed(relative.parents):
            if parent in directories:
                continue
            directories[parent] = ET.SubElement(
                directories[parent.parent], "Directory", Id=wix_id("D_", parent.as_posix()),
                Name=parent.name,
            )
        parent = directories[relative.parent]
        identifier = wix_id("F_", relative.as_posix())
        component = ET.SubElement(
            parent, "Component", Id=identifier,
            Guid=str(uuid.uuid5(UPGRADE_CODE, relative.as_posix().casefold())),
        )
        ET.SubElement(component, "File", Id=identifier, Source=str(file))
        ET.SubElement(
            component, "RegistryValue", Root="HKCU", Key=PRODUCT_KEY + r"\Files",
            Name=identifier, Value="1", Type="integer", KeyPath="yes",
        )
        if relative.parent not in cleanup:
            ET.SubElement(component, "RemoveFolder", Id="Remove_" + parent.attrib["Id"], On="uninstall")
            cleanup.add(relative.parent)
        ET.SubElement(feature, "ComponentRef", Id=identifier)

    for standard, directory, component_id in (
        ("DesktopFolder", "METROFUSEDESKTOP", "DesktopShortcut"),
        ("ProgramMenuFolder", "METROFUSESTARTMENU", "StartMenuShortcut"),
    ):
        known_folder = ET.SubElement(package, "StandardDirectory", Id=standard)
        destination = ET.SubElement(known_folder, "Directory", Id=directory, Name=".")
        component = ET.SubElement(destination, "Component", Id=component_id, Guid="*")
        ET.SubElement(
            component, "Shortcut", Id=component_id, Name="MetroFuse",
            Target="[INSTALLFOLDER]MetroFuse.exe", WorkingDirectory="INSTALLFOLDER",
            Icon="MetroFuse.exe", Advertise="no",
        )
        ET.SubElement(
            component, "RegistryValue", Root="HKCU", Key=PRODUCT_KEY, Name=directory,
            Value=f"[{directory}]", Type="string", KeyPath="yes",
        )
        ET.SubElement(feature, "ComponentRef", Id=component_id)
    add_completion_dialog(package)
    ET.indent(root)
    return ET.ElementTree(root)


def main():
    parser = argparse.ArgumentParser(description="Build a per-user MetroFuse Windows x64 MSI.")
    parser.add_argument("portable_zip", type=Path)
    parser.add_argument("--wix", type=Path, required=True, help="Path to WiX 5.0.2 wix.exe")
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    args.output_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="metrofuse-msi-", dir=args.output_dir) as scratch:
        scratch = Path(scratch).resolve()
        payload = scratch / "payload"
        version = extract_payload(args.portable_zip, payload)
        source = scratch / "MetroFuse.wxs"
        create_wix_source(payload, version).write(source, encoding="utf-8", xml_declaration=True)
        output = args.output_dir / f"MetroFuse-Setup-v{version}-Windows-x64.msi"
        if output.exists():
            raise FileExistsError(output)
        staging = scratch / output.name
        subprocess.run(
            [str(args.wix.resolve()), "build", "-arch", "x64", "-pdbtype", "none",
             "-o", str(staging), str(source)],
            check=True,
        )
        staging.rename(output)
    print(output.resolve())


if __name__ == "__main__":
    main()
