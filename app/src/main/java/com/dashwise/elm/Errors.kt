package com.dashwise.elm

open class ObdException(message: String) : Exception(message)

class LinkLostException(message: String = "Bluetooth link lost") : ObdException(message)

class ElmTimeoutException(command: String) : ObdException("No '>' prompt after $command")

class ElmErrorException(message: String) : ObdException(message)
