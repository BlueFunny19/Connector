rootProject.name = "connector"

include("transformer")
includeBuild("../adapter")
includeBuild("../auto-renaming-tool")
includeBuild("../forgified-fabric-loader")